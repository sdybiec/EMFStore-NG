package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.ByteArrayOutputStream;
import java.io.ObjectOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The <b>snapshot-policy tuning curve</b> (spec §6.2, §13.3.1): the operator's table for choosing the
 * snapshot interval. The E2E benchmark's sweep is a wide-vs-tight <em>binary</em>; this sweeps the interval
 * across a full range and prints, per interval, both halves of the tradeoff:
 *
 * <ul>
 *   <li><b>replay cost</b> — mean replay depth and the resolve time it drives, measured as the
 *       <i>average over versions sampled across the whole history</i> (not just the head, which can happen
 *       to land on a snapshot). Average replay depth grows ≈ {@code (interval-1)/2}.</li>
 *   <li><b>storage cost</b> — the number of snapshots retained and their total serialized size.</li>
 * </ul>
 *
 * As the interval widens, snapshots and storage fall while replay depth and resolve time rise — the two
 * curves cross at the knee an operator should tune toward. Runs on both {@link GutenbergFixture} datasets;
 * the large one makes per-op replay cost material, so the crossover actually moves.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=SnapshotPolicyCurveBenchmarkTest -Dvellum.bench=true}
 * ({@code -Dvellum.bench.large=true} to add the real dataset). Tunables:
 * {@code -Dvellum.bench.intervals} (1,5,10,25,50,100), {@code .sweepVersions} (100),
 * {@code .editsPerVersion} (5), {@code .resolveIters} (20).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class SnapshotPolicyCurveBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 2_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versionsKnob = Integer.getInteger("vellum.bench.sweepVersions", 100);
    private final int editsPerVersion = Integer.getInteger("vellum.bench.editsPerVersion", 5);
    private final int resolveItersKnob = Integer.getInteger("vellum.bench.resolveIters", 20);
    private final String intervalsCsv = System.getProperty("vellum.bench.intervals", "1,5,10,25,50,100");

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "snap-curve");

    /** One measured point on the curve. */
    private record Row(int interval, int snapshots, long storageBytes, double meanDepth,
                       double resolveMeanMs, double resolveP95Ms) {
    }

    @Test
    void snapshotPolicyCurve() throws Exception {
        int[] intervals = parseIntervals(intervalsCsv);
        List<GutenbergFixture> fixtures = new ArrayList<>();
        fixtures.add(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            fixtures.add(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }

        for (GutenbergFixture fx : fixtures) {
            boolean large = fx.dataset() == GutenbergFixture.Dataset.REAL_LARGE;
            int versions = large ? Math.min(30, versionsKnob) : versionsKnob;
            System.out.printf("%n==== snapshot-policy curve: %s — %,d elements, %,d versions ====%n",
                    fx.label(), fx.elementCount(), versions);
            System.out.printf("  %-9s %-11s %-12s %-11s %-13s %-9s%n",
                    "interval", "snapshots", "storage", "mean depth", "resolve mean", "p95");

            List<Row> rows = new ArrayList<>();
            for (int interval : intervals) {
                Row row = measureInterval(fx, interval, versions, large);
                rows.add(row);
                System.out.printf("  %-9d %-11d %-12s %-11.1f %-13s %-9s%n",
                        row.interval(), row.snapshots(), humanBytes(row.storageBytes()),
                        row.meanDepth(), ms(row.resolveMeanMs()), ms(row.resolveP95Ms()));
            }

            // Curve sanity: widening the interval trades storage for replay. The tightest interval keeps the
            // most snapshots and the shallowest replay; the widest keeps the fewest and the deepest.
            Row tightest = rows.get(0);
            Row widest = rows.get(rows.size() - 1);
            assertTrue(tightest.interval() < widest.interval(), "intervals must be given ascending");
            assertTrue(tightest.snapshots() >= widest.snapshots(),
                    "a tighter interval retains at least as many snapshots");
            assertTrue(tightest.meanDepth() <= widest.meanDepth() + 1e-9,
                    "a tighter interval replays no deeper on average");
        }
    }

    /** Builds a repo of {@code versions} commits at {@code interval}, then measures both halves of the tradeoff. */
    private Row measureInterval(GutenbergFixture fx, int interval, int versions, boolean large) throws Exception {
        PerformanceMetrics build = new PerformanceMetrics();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), interval).withMetrics(build);
        RepositoryService service = new RepositoryService(engine).withMetrics(build);
        VersionId base = service.share("s", fx.copy(), log).id();

        ProjectSpace ps = new ProjectSpace("s", fx.copy(), base);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        SynchronizationController ctrl = new SynchronizationController(service, ps);
        for (int v = 0; v < versions; v++) {
            fx.applyEdits(recorder, editsPerVersion, 9_000L * (v + 1) + interval);
            CommitResult r = ctrl.commit(log);
            assertEquals(CommitResult.Status.COMMITTED, r.status(), "sweep commit should advance the head");
        }

        // Storage half: how many snapshots were retained, and their total serialized size.
        List<Version> history = engine.history("s", Branch.DEFAULT);
        int snapshots = 0;
        long storageBytes = 0;
        for (Version version : history) {
            if (version.hasSnapshot()) {
                snapshots++;
                storageBytes += serializedBytes(version.snapshot());
            }
        }

        // Replay half: resolve a sample of versions spread across the whole history — average-case cost, so a
        // snapshotted head can't flatter the interval. Warm the path, then time with a fresh metrics whose
        // histogram gives the mean replay depth over exactly the sampled resolves.
        List<VersionId> sample = evenlySpaced(history, Math.min(8, history.size()));
        for (VersionId id : sample) {
            engine.resolve("s", id); // warmup (JIT)
        }
        // Settle the heap before timing: at a tight interval on a large model the retained snapshots plus the
        // serialization churn above leave garbage whose GC would otherwise land inside the timed loop and inflate
        // resolve times — an artifact that would wrongly make the tightest interval look the slowest to resolve.
        System.gc();
        PerformanceMetrics measure = new PerformanceMetrics();
        engine.withMetrics(measure);
        int iters = large ? Math.min(5, resolveItersKnob) : resolveItersKnob;
        List<Long> times = new ArrayList<>(iters * sample.size());
        for (int i = 0; i < iters; i++) {
            for (VersionId id : sample) {
                times.add(time(() -> engine.resolve("s", id)));
            }
        }
        long[] sorted = times.stream().mapToLong(Long::longValue).sorted().toArray();
        double meanDepth = measure.resolveReplayDepth().count() == 0
                ? 0.0 : measure.resolveReplayDepth().sum() / measure.resolveReplayDepth().count();
        return new Row(interval, snapshots, storageBytes, meanDepth,
                meanMs(sorted), pct(sorted, 95) / 1e6);
    }

    // ---- helpers --------------------------------------------------------------

    private static int[] parseIntervals(String csv) {
        String[] parts = csv.split(",");
        int[] intervals = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            intervals[i] = Integer.parseInt(parts[i].trim());
        }
        Arrays.sort(intervals); // ascending, so the curve reads tight → wide
        return intervals;
    }

    /** Picks {@code count} evenly-spaced version ids across an oldest-first history (always includes the head). */
    private static List<VersionId> evenlySpaced(List<Version> history, int count) {
        List<VersionId> ids = new ArrayList<>(count);
        if (count <= 1) {
            ids.add(history.get(history.size() - 1).id());
            return ids;
        }
        for (int i = 0; i < count; i++) {
            int idx = (int) Math.round((double) i * (history.size() - 1) / (count - 1));
            ids.add(history.get(idx).id());
        }
        return ids;
    }

    private static long serializedBytes(Object o) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(o);
        }
        return bytes.size();
    }

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1f KB", bytes / 1024.0);
    }

    private static long time(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return System.nanoTime() - t;
    }

    private static double meanMs(long[] ns) {
        long sum = 0;
        for (long v : ns) {
            sum += v;
        }
        return ns.length == 0 ? 0.0 : sum / (double) ns.length / 1e6;
    }

    private static long pct(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static String ms(double v) {
        return String.format("%.2f ms", v);
    }
}
