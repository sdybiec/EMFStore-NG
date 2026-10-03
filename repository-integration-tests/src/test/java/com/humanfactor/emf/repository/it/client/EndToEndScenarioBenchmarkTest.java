package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture.Dataset;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The <b>end-to-end</b> Vellum benchmark: the full path length — offline edit → durable log → recover →
 * commit → server versioning/snapshot/lock → checkout — run against both datasets the harness offers
 * ({@link GutenbergFixture}), so every scenario reports a synthetic and (opt-in) a real-data baseline.
 *
 * <p>Four scenarios, each a common way an offline client stresses a deployment:
 * <ul>
 *   <li><b>cold checkout</b> — materialize the base model into a client (server {@code resolve} cost).</li>
 *   <li><b>offline edit → commit cycle</b> — the full client round-trip, per-phase (checkout / record durably /
 *       recover / commit), p50/p95/p99.</li>
 *   <li><b>snapshot-interval sweep</b> — commit K versions, then {@code resolve} the head under a wide vs a
 *       tight snapshot interval; prints the {@link PerformanceMetrics} replay depth and the checkout time it
 *       drives (§13.3.1). On the real 30k-element model the replay-vs-snapshot tradeoff is unmistakable.</li>
 *   <li><b>two-client contention</b> — N clients committing disjoint edits to one branch: optimistic reject →
 *       update → retry; prints effective throughput, the retry tax, and {@code staleBaseRejectionRatio}.</li>
 * </ul>
 *
 * <p>Opt-in (kept out of the normal suite). The real dataset is loaded only when separately gated, because
 * its 3.9&nbsp;MB parse and ~30k-element working copies are heavy:
 * <pre>mvn -q test -Dtest=EndToEndScenarioBenchmarkTest -Dvellum.bench=true            # synthetic only
 * mvn -q test -Dtest=EndToEndScenarioBenchmarkTest -Dvellum.bench=true -Dvellum.bench.large=true</pre>
 * Tunables: {@code -Dvellum.bench.modelBooks} (2000), {@code .cycles} (60), {@code .editsPerCycle} (100),
 * {@code .sweepVersions} (40), {@code .threads} (4), {@code .commitsPerThread} (50).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class EndToEndScenarioBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 2_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int cyclesKnob = Integer.getInteger("vellum.bench.cycles", 60);
    private final int editsPerCycle = Integer.getInteger("vellum.bench.editsPerCycle", 100);
    private final int sweepVersionsKnob = Integer.getInteger("vellum.bench.sweepVersions", 40);
    private final int threadsKnob = Integer.getInteger("vellum.bench.threads", 4);
    private final int commitsPerThread = Integer.getInteger("vellum.bench.commitsPerThread", 50);

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "e2e");

    @Test
    void benchmarkEndToEnd(@TempDir Path work) throws Exception {
        List<GutenbergFixture> fixtures = new ArrayList<>();
        fixtures.add(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            fixtures.add(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }

        for (GutenbergFixture fx : fixtures) {
            System.out.printf("%n==== dataset: %s — %,d elements, %,d books, %d cores ====%n",
                    fx.label(), fx.elementCount(), fx.bookCount(), Runtime.getRuntime().availableProcessors());
            coldCheckout(fx);
            offlineEditCommitCycle(fx, work.resolve(fx.dataset().name()));
            snapshotIntervalSweep(fx);
            twoClientContention(fx);
        }
    }

    // ---- scenario 1: cold checkout --------------------------------------------

    private void coldCheckout(GutenbergFixture fx) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("g", fx.copy(), log);
        for (int i = 0; i < 3; i++) {
            service.checkout("g"); // warmup
        }
        int iters = large(fx) ? 10 : 30;
        long[] times = new long[iters];
        for (int i = 0; i < iters; i++) {
            times[i] = time(() -> service.checkout("g"));
        }
        Arrays.sort(times);
        System.out.printf("  cold checkout             %8.2f ms   (%,.0f elements/s;  p50 %.2f  p95 %.2f ms)%n",
                meanMs(times), fx.elementCount() / (meanMs(times) / 1e3), ms(pct(times, 50)), ms(pct(times, 95)));
    }

    // ---- scenario 2: offline edit → commit cycle ------------------------------

    private void offlineEditCommitCycle(GutenbergFixture fx, Path base) {
        int cycles = large(fx) ? Math.min(15, cyclesKnob) : cyclesKnob;
        int warm = Math.min(5, cycles);
        long[] checkout = new long[cycles];
        long[] record = new long[cycles];
        long[] recover = new long[cycles];
        long[] commit = new long[cycles];
        long[] total = new long[cycles];
        long wall = System.nanoTime();
        for (int i = -warm; i < cycles; i++) {
            long[] ph = new long[4];
            oneCycle(fx, base.resolve("c" + i), i, ph);
            if (i >= 0) {
                checkout[i] = ph[0];
                record[i] = ph[1];
                recover[i] = ph[2];
                commit[i] = ph[3];
                total[i] = ph[0] + ph[1] + ph[2] + ph[3];
            }
        }
        double wallSeconds = (System.nanoTime() - wall) / 1e9;
        Arrays.sort(total);
        System.out.printf("  offline edit→commit cycle (%,d cycles, %,d edits each, per-phase mean):%n",
                cycles, editsPerCycle);
        System.out.printf("    checkout + share model  %8.2f ms%n", meanMs(checkout));
        System.out.printf("    record edits (durable)  %8.2f ms%n", meanMs(record));
        System.out.printf("    reopen (recover log)    %8.2f ms%n", meanMs(recover));
        System.out.printf("    commit (encode+server)  %8.2f ms%n", meanMs(commit));
        System.out.printf("    ---- total cycle        %8.2f ms   (%,.1f cycles/s;  p50 %.2f  p95 %.2f  p99 %.2f ms)%n",
                meanMs(total), cycles / wallSeconds, ms(pct(total, 50)), ms(pct(total, 95)), ms(pct(total, 99)));
    }

    /** One full offline cycle against a fresh, independent server; fills {@code phases} with ns per phase. */
    private void oneCycle(GutenbergFixture fx, Path dir, int cycle, long[] phases) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());

        // Phase 0 — check out / share: the client holds a working copy; the server holds the base.
        long t = System.nanoTime();
        Project workingCopy = fx.copy();
        VersionId base = service.share("g", fx.copy(), log).id();
        phases[0] = System.nanoTime() - t;

        // Phase 1 — record N feature-aware edits offline, group-commit durable (one fsync at the save point).
        t = System.nanoTime();
        ProjectSpace ps = new ProjectSpace("g", workingCopy, base);
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        fx.applyEdits(recorder, editsPerCycle, 1_000L * (cycle + 1) + 7);
        ps.flush(); // save point: one fsync makes the whole burst power-durable
        phases[1] = System.nanoTime() - t;

        // Closed before the reopen, and outside both timers. Phase 2 claims to model reopening a workspace, and
        // a reopen follows a close — leaving this space open left two of them on one directory, which is what
        // `PendingLogHeldElsewhereException` exists to refuse. It refused this benchmark from the day it landed;
        // see the gate-health note in docs/design/verification-map.md.
        ps.close();

        // Phase 2 — reopen: recover base + pending from the durable log.
        t = System.nanoTime();
        ProjectSpace recovered = ProjectSpace.recover(dir, fx.copy());
        phases[2] = System.nanoTime() - t;

        // Phase 3 — commit the recovered pending set through the full sync path.
        t = System.nanoTime();
        CommitResult result = new SynchronizationController(service, recovered).commit(log);
        phases[3] = System.nanoTime() - t;
        if (cycle >= 0) {
            assertEquals(CommitResult.Status.COMMITTED, result.status(), "offline cycle should commit");
        }
        recovered.close();
    }

    // ---- scenario 3: snapshot-interval sweep (the replay-vs-snapshot tradeoff) -

    private void snapshotIntervalSweep(GutenbergFixture fx) {
        int versions = large(fx) ? Math.min(25, sweepVersionsKnob) : sweepVersionsKnob;
        long[] wide = sweepOnce(fx, 1_000_000, versions); // snapshot only v0 → head replays every version
        long[] tight = sweepOnce(fx, 1, versions);        // snapshot every version → head replays nothing
        System.out.printf("  snapshot-interval sweep (%,d versions committed, then resolve head):%n", versions);
        System.out.printf("    wide  (v0 only)   replay depth %,3d   checkout %8.2f ms%n", wide[0], ms(wide[1]));
        System.out.printf("    tight (every ver) replay depth %,3d   checkout %8.2f ms   (%.1fx faster resolve)%n",
                tight[0], ms(tight[1]), wide[1] / (double) Math.max(1, tight[1]));
        assertTrue(wide[0] >= tight[0], "a wider interval must not replay fewer versions");
    }

    /** Commits {@code versions} feature-aware versions under {@code interval}, then resolves head. Returns {peakReplayDepth, checkoutNs}. */
    private long[] sweepOnce(GutenbergFixture fx, int interval, int versions) {
        PerformanceMetrics metrics = new PerformanceMetrics();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), interval).withMetrics(metrics);
        RepositoryService service = new RepositoryService(engine).withMetrics(metrics);
        VersionId base = service.share("s", fx.copy(), log).id();

        ProjectSpace ps = new ProjectSpace("s", fx.copy(), base);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        SynchronizationController ctrl = new SynchronizationController(service, ps);
        for (int v = 0; v < versions; v++) {
            fx.applyEdits(recorder, 5, 7_000L * (v + 1)); // small change set — the version count is what matters here
            CommitResult r = ctrl.commit(log);
            assertEquals(CommitResult.Status.COMMITTED, r.status(), "sweep commit should advance the head");
        }
        long t = System.nanoTime();
        service.checkout("s"); // resolve head → records replay depth on the engine
        long checkoutNs = System.nanoTime() - t;
        return new long[] {metrics.peakReplayDepth(), checkoutNs};
    }

    // ---- scenario 4: two-client contention ------------------------------------

    /**
     * The stuck-detector on the contended-commit retry — not a retry budget, and this loop does not back off.
     *
     * <p>That is the opposite of the choice {@code FleetConnectionPoolBenchmarkTest} and
     * {@code HundredClientContentionBenchmarkTest} make, so it is worth saying why rather than leaving the two to
     * look like an inconsistency. Those benchmarks ask <em>how a fleet of well-behaved clients fares under
     * contention</em>, and a client that spins is not well-behaved: it holds its pooled connection while it does,
     * which changes the answer. This scenario asks a different question — the raw cost of a stale-base rejection
     * and rebase on a serialized in-memory endpoint — and there the retry is the instrument, not the subject.
     * Backing off here would mean the reported commits/s was largely measuring the sleep.
     *
     * <p>What makes that safe is width: a handful of threads on disjoint elements, so a rejection is answered by
     * one rebase and the retry lands. The spin does not converge into a stampede at this size, and the guard
     * exists to say so loudly if that assumption ever stops holding.
     */
    private static final int SPIN_GUARD = 10_000;

    private void twoClientContention(GutenbergFixture fx) {
        int threads = Math.max(2, Math.min(threadsKnob, fx.bookCount()));
        PerformanceMetrics metrics = new PerformanceMetrics();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withMetrics(metrics);
        RepositoryEndpoint endpoint = serialized(service); // single-lock server: reads+writes atomic per project
        VersionId base = service.share("k", fx.copy(), log).id();

        AtomicInteger commits = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        AtomicInteger exhausted = new AtomicInteger();
        long wall = runThreads(threads, t -> {
            ProjectSpace ps = new ProjectSpace("k", fx.copy(), base);
            SynchronizationController ctrl = new SynchronizationController(endpoint, ps, Branch.DEFAULT,
                    new FineGrainedConflictDetection(), "t" + t);
            ModelElementId mine = fx.bookIds().get(t % fx.bookCount()); // disjoint element per thread
            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(ps);
            for (int i = 0; i < commitsPerThread; i++) {
                recorder.setAttribute(mine, "title", "t" + t + "-v" + i); // overwrite one feature (constant size)
                // RETRY-POLICY: immediate, deliberately — see SPIN_GUARD. This scenario measures the raw cost of a
                // stale-base rejection and rebase, so the retry is the instrument, not the subject; a backoff here
                // would make the reported commits/s largely a measurement of the sleep. Safe only because the width
                // is a handful of threads on disjoint elements, which SPIN_GUARD exists to notice the end of.
                CommitResult result = ctrl.commit(log);
                int guard = 0;
                while (result.status() == CommitResult.Status.REJECTED && guard++ < SPIN_GUARD) {
                    if (ctrl.update().isConflict()) {
                        conflicted.incrementAndGet();
                        break; // disjoint edits should never hard-conflict; bail rather than spin
                    }
                    retries.incrementAndGet();
                    result = ctrl.commit(log);
                }
                if (guard >= SPIN_GUARD) {
                    exhausted.incrementAndGet();
                }
                if (result.status() == CommitResult.Status.COMMITTED) {
                    commits.incrementAndGet();
                }
            }
        });
        double seconds = wall / 1e9;
        System.out.printf("  two-client contention (%d clients × %,d commits, disjoint books):%n",
                threads, commitsPerThread);
        System.out.printf("    %,d commits in %.2fs  (%,.0f commits/s;  %,d retries, %.2f/commit;  reject-ratio %.3f)%n",
                commits.get(), seconds, commits.get() / seconds, retries.get(),
                retries.get() / (double) Math.max(1, commits.get()), metrics.staleBaseRejectionRatio());
        assertEquals(threads * commitsPerThread, commits.get(),
                "every commit should eventually succeed. " + exhausted.get() + " spun out the " + SPIN_GUARD
                        + "-attempt guard and " + conflicted.get() + " bailed on a hard conflict — the two mean "
                        + "opposite things (the first is a commit path that stopped making progress, the second is "
                        + "a merge that should be impossible on disjoint elements), and a bare count of commits "
                        + "cannot tell them apart");
    }

    // ---- helpers --------------------------------------------------------------

    private static boolean large(GutenbergFixture fx) {
        return fx.dataset() == Dataset.REAL_LARGE;
    }

    /** Wraps the service so every call is atomic per project — a single-lock server, race-free to read. */
    private static RepositoryEndpoint serialized(RepositoryService service) {
        return new RepositoryEndpoint() {
            @Override
            public synchronized Version commit(String projectId, String branch, VersionId expectedBase,
                    ChangePackage cp, LogMessage log, String owner) {
                return service.commit(projectId, branch, expectedBase, cp, log, owner);
            }

            @Override
            public synchronized VersionId headOf(String projectId, String branch) {
                return service.headOf(projectId, branch);
            }

            @Override
            public synchronized List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
                return service.getChanges(projectId, from, to);
            }

            @Override
            public synchronized LockToken acquireLock(String projectId, String owner) {
                return service.acquireLock(projectId, owner);
            }

            @Override
            public synchronized void releaseLock(String projectId, LockToken token) {
                service.releaseLock(projectId, token);
            }
        };
    }

    private static long runThreads(int n, java.util.function.IntConsumer body) {
        Thread[] pool = new Thread[n];
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> failures = new ArrayList<>();
        for (int t = 0; t < n; t++) {
            int id = t;
            pool[t] = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    body.accept(id);
                } catch (Throwable e) {
                    synchronized (failures) {
                        failures.add(e);
                    }
                }
            });
            pool[t].start();
        }
        try {
            ready.await();
            long start = System.nanoTime();
            go.countDown();
            for (Thread thread : pool) {
                thread.join();
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("worker failed", failures.get(0));
            }
            return System.nanoTime() - start;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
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
        return sum / (double) ns.length / 1e6;
    }

    private static long pct(long[] sorted, double p) {
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static double ms(long ns) {
        return ns / 1e6;
    }
}
