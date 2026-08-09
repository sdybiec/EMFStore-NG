package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * <b>Long-divergence merge</b> (spec §7.2, §8): the common offline case the fixed-size merge benchmark
 * doesn't cover — a client that has been away long enough that its base is <em>hundreds</em> of versions
 * behind head. Syncing back costs three things that all grow with the divergence span: fetching
 * {@code getChanges(base→head)}, detecting conflicts against the local pending set (O(local × incoming)),
 * and applying/merging. This sweeps the divergence depth and measures both sync-back paths per depth:
 *
 * <ul>
 *   <li><b>catch-up</b> — local edits on elements/features the incoming span never touched, so a plain
 *       {@link SynchronizationController#update()} integrates cleanly ({@code UPDATED}): the cost of
 *       fetching + scanning + applying a big incoming span.</li>
 *   <li><b>merge</b> — local edits that overlap the incoming span on the same element+feature, so the
 *       operation-based {@link SynchronizationController#update(com.humanfactor.emf.repository.merge.HeadlessMergePolicy)}
 *       merges it ({@code MERGED}): the added cost of the merger over plain detection.</li>
 * </ul>
 *
 * The server span is built from a <em>distinct feature per version</em>, so canonization cannot collapse it
 * and the span grows linearly with depth — asserted, so the curve reflects real divergence, not a flattened
 * one. Correctness is asserted (the expected update status at every depth); the scaling is in the numbers.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=LongDivergenceMergeBenchmarkTest -Dvellum.bench=true}
 * ({@code -Dvellum.bench.large=true} adds the real dataset). Tunables: {@code -Dvellum.bench.depths}
 * (10,50,100,250,500), {@code .opsPerServerVersion} (3), {@code .localOps} (30), {@code .iters} (20).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class LongDivergenceMergeBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 2_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int opsPerServerVersion = Integer.getInteger("vellum.bench.opsPerServerVersion", 3);
    private final int localOps = Integer.getInteger("vellum.bench.localOps", 30);
    private final int itersKnob = Integer.getInteger("vellum.bench.iters", 20);
    private final String depthsCsv = System.getProperty("vellum.bench.depths", "10,50,100,250,500");

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "divergence");

    @Test
    void benchmarkLongDivergenceMerge() throws Exception {
        int[] depths = parse(depthsCsv);
        List<GutenbergFixture> fixtures = new ArrayList<>();
        fixtures.add(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            fixtures.add(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }

        for (GutenbergFixture fx : fixtures) {
            boolean large = fx.dataset() == GutenbergFixture.Dataset.REAL_LARGE;
            int serverRange = Math.min(Math.max(1, fx.bookCount() / 2), 500);
            int iters = large ? Math.min(5, itersKnob) : itersKnob;
            System.out.printf("%n==== long-divergence merge: %s — %,d elements ====%n",
                    fx.label(), fx.elementCount());
            System.out.printf("  %-9s %-11s %-16s %-16s%n", "depth", "span ops", "catch-up", "merge");

            for (int depth : depths) {
                if (large && depth > 100) {
                    continue; // building hundreds of versions on the 30k model is too heavy for the gated run
                }
                measureDepth(fx, depth, serverRange, iters);
            }
        }
    }

    private void measureDepth(GutenbergFixture fx, int depth, int serverRange, int iters) {
        // Build a server whose head is `depth` versions ahead of v0, each version editing a fresh feature so the
        // getChanges(v0→head) span is depth*opsPerServerVersion distinct ops (canonization can't collapse it).
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId v0 = service.share("d", fx.copy(), log).id();
        ProjectSpace bg = new ProjectSpace("d", fx.copy(), v0);
        ApiChangeRecorder bgRecorder = new ApiChangeRecorder();
        bgRecorder.install(bg);
        SynchronizationController bgCtrl = new SynchronizationController(service, bg);
        for (int v = 0; v < depth; v++) {
            serverEdits(bgRecorder, fx, serverRange, v);
            CommitResult r = bgCtrl.commit(log);
            assertEquals(CommitResult.Status.COMMITTED, r.status(), "background commit should advance the head");
        }
        VersionId head = service.headOf("d", Branch.DEFAULT);
        int span = service.getChanges("d", v0, head).size();
        assertEquals(depth * opsPerServerVersion, span, "the divergence span must grow with depth (no collapse)");

        double catchUpMs = measureUpdate(service, fx, v0, serverRange, false, iters);
        double mergeMs = measureUpdate(service, fx, v0, serverRange, true, iters);
        System.out.printf("  %-9d %-11d %-16s %-16s%n", depth, span,
                String.format("%.2f ms", catchUpMs), String.format("%.2f ms", mergeMs));
    }

    /**
     * Times only the {@code update} call (client setup is untimed): a fresh client at v0 with local pending,
     * either disjoint from the incoming span (plain update → {@code UPDATED}) or overlapping it (merge-policy
     * update → {@code MERGED}). Returns the mean update time in ms.
     */
    private double measureUpdate(RepositoryService service, GutenbergFixture fx, VersionId v0,
                                 int serverRange, boolean overlap, int iters) {
        int warm = Math.min(3, iters);
        long total = 0;
        for (int i = -warm; i < iters; i++) {
            ProjectSpace client = new ProjectSpace("d", fx.copy(), v0);
            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(client);
            if (overlap) {
                localOverlapEdits(recorder, fx, serverRange);
            } else {
                localDisjointEdits(recorder, fx, serverRange);
            }
            SynchronizationController ctrl = new SynchronizationController(service, client, Branch.DEFAULT,
                    new FineGrainedConflictDetection(), "client");

            long t = System.nanoTime();
            UpdateResult result = overlap ? ctrl.update(new PreferLocalPolicy()) : ctrl.update();
            long elapsed = System.nanoTime() - t;

            assertEquals(overlap ? UpdateResult.Status.MERGED : UpdateResult.Status.UPDATED, result.status(),
                    (overlap ? "overlapping" : "disjoint") + " local edits should " + (overlap ? "merge" : "update"));
            if (i >= 0) {
                total += elapsed;
            }
        }
        return total / (double) iters / 1e6;
    }

    // ---- edit generators ------------------------------------------------------

    /** Server version {@code v}: fresh features on cycling books in [0, serverRange) — a non-collapsing span. */
    private void serverEdits(ApiChangeRecorder recorder, GutenbergFixture fx, int serverRange, int v) {
        ModelElementId book = fx.bookIds().get(v % serverRange);
        for (int j = 0; j < opsPerServerVersion; j++) {
            recorder.setAttribute(book, "sf" + v + "_" + j, "srv" + v);
        }
    }

    /** Local edits on books beyond serverRange — the incoming span never touches these, so update is clean. */
    private void localDisjointEdits(ApiChangeRecorder recorder, GutenbergFixture fx, int serverRange) {
        int n = fx.bookCount();
        for (int i = 0; i < localOps; i++) {
            recorder.setAttribute(fx.bookIds().get((serverRange + i) % n), "lf" + i, "loc" + i);
        }
    }

    /** Local edits that collide with the incoming span on exactly one (book, feature): a real hard conflict. */
    private void localOverlapEdits(ApiChangeRecorder recorder, GutenbergFixture fx, int serverRange) {
        recorder.setAttribute(fx.bookIds().get(0), "sf0_0", "local"); // == server v0,j0 → conflict → merge
        int n = fx.bookCount();
        for (int i = 1; i < localOps; i++) {
            recorder.setAttribute(fx.bookIds().get((serverRange + i) % n), "lf" + i, "loc" + i);
        }
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] depths = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            depths[i] = Integer.parseInt(parts[i].trim());
        }
        java.util.Arrays.sort(depths);
        return depths;
    }
}
