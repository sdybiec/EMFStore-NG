package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import com.humanfactor.emf.repository.client.workspace.SyncRetry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>One hundred clients on one shared project</b> — the deployment shape the harness proves correct at four to
 * six actors and had never measured at the size a real installation runs.
 *
 * <h2>The questions this exists to answer with numbers</h2>
 * Reading the lock implementation answers what <em>can</em> happen; only running it answers what <em>does</em>.
 * Three things were argued from the code and are measured here instead:
 *
 * <ol>
 *   <li><b>Does a sync outlive its lease?</b> {@code LockManager.DEFAULT_LEASE_MILLIS} is 30 s, there is no
 *       renewal or heartbeat anywhere in {@code SynchronizationController.sync}, and
 *       {@code RepositoryEndpoint.acquireLock} takes no lease parameter — so a sync slower than 30 s loses the
 *       project mid-flight. Whether that is a live risk or a wide margin is a measurement, not an opinion, and it
 *       is the ratio of the lease to the <em>observed</em> sync duration at full contention.</li>
 *   <li><b>Does anyone starve?</b> Acquisition is non-blocking with no queue and no FIFO, so the aggressive
 *       caller wins and nothing promises the polite one ever does. The number that settles it is the spread
 *       between the busiest and the quietest client, not the average.</li>
 *   <li><b>What does the optimistic path cost at this width?</b> Every client committing against one branch
 *       makes every other client's base stale. The retry tax is the interesting figure, and so is whether the
 *       run converges at all.</li>
 * </ol>
 *
 * <h2>What it measures, under symmetric retry</h2>
 * Both paths back off identically after a refusal. That was not always true — the locked path slept on a refused
 * lock while the optimistic path retried a stale base immediately — so every comparison below predates a fix and
 * has been re-measured since.
 *
 * <ul>
 *   <li><b>The lease is not the constraint.</b> Longest observed hold is 19&nbsp;ms at 200 elements, 39&nbsp;ms at
 *       1,000 and 288&nbsp;ms at 5,000, against a 30&nbsp;s lease — 1,575x, 777x and 104x headroom. What a user
 *       waits for is the queue in front of the lock, not the lock itself.</li>
 *   <li><b>Nobody starves.</b> Every client lands every edit at every size on both paths: min 5, max 5. Attempt
 *       counts spread 3–4x, but non-blocking acquisition with no queue did not produce the starvation its shape
 *       suggests.</li>
 *   <li><b>Commit rejections under the lock are zero</b> at every size, while the optimistic path pays 45–47%
 *       stale-base rejections. Holding the lock means head cannot move underneath.</li>
 *   <li><b>Which path is faster depends on the model, and it reverses.</b> Wall clock for the whole run: locked
 *       is 1.6x slower at 200 elements, level at 1,000, and <b>2x faster at 5,000</b>. Under the old asymmetric
 *       retry optimistic led at every size (3.9x at 200, 1.6x at 5,000), which is how a harness policy can
 *       reverse a conclusion rather than merely scale it.</li>
 * </ul>
 *
 * <h2>Substrate, and why it is the in-process one</h2>
 * One shared {@link RepositoryService} with real threads. The lock and the commit critical section are the
 * subject, and both are server-side; putting HTTP or JDBC underneath would add transport and datastore latency
 * to every measurement without changing the contention being measured, and would move the bottleneck somewhere
 * this is not asking about. The fleet's own scaling ceiling is measured separately by
 * {@code FleetThroughputBenchmarkTest}; the connection-pool question that raises is named in the report below
 * and is explicitly <em>not</em> answered here.
 */
class HundredClientContentionBenchmarkTest {

    private static final String P = "shared";
    private static final int CLIENTS = 100;
    private static final int EDITS_PER_CLIENT = 5;
    /**
     * A wall-clock budget rather than an attempt budget, and the distinction is not cosmetic. The first version of
     * this counted attempts and spun without backoff: all 100 clients exhausted 200 attempts each in 220 ms, and
     * the run reported 98 of 100 clients starved. That number was as much a property of the harness as of the
     * lock — a real client that is refused waits before asking again. Backing off turns the question from "how
     * many shots does a spinning client get" into the one worth asking: given a client that behaves, does the
     * locked path converge at this width, and how long does it take?
     */
    private static final long DEADLINE_MILLIS = 60_000;

    /** Backoff bounds for a refused lock: exponential from 1 ms, capped, with jitter so retries do not convoy. */
    private static final long BACKOFF_MIN_MILLIS = 1;
    private static final long BACKOFF_MAX_MILLIS = 50;

    /**
     * The retry policy both client shapes run, taken from the SDK rather than re-implemented here.
     *
     * <p>This class is where the 98-in-100 measurement was made, and {@code SyncRetry} is the type that exists
     * because of it — so the harness running its own copy of the schedule was the one arrangement guaranteed to
     * stop these numbers from ever contradicting the SDK. Both {@link #lockedClient} and {@link #optimisticClient}
     * take their budget from here, which is also what now makes the two paths symmetric structurally instead of by
     * two hand-maintained blocks agreeing.
     */
    private static final SyncRetry CLIENT_RETRY = SyncRetry.defaults()
            .withBackoff(Duration.ofMillis(BACKOFF_MIN_MILLIS), Duration.ofMillis(BACKOFF_MAX_MILLIS));

    /**
     * One edit's budget: the backoff restarts, but the client's overall deadline keeps running down.
     *
     * <p>The two bounds are deliberately scoped differently and always were. {@link #DEADLINE_MILLIS} covers the
     * client's whole run — five edits — so a client cannot mask a starved edit by being given a fresh minute for
     * each one. The backoff, by contrast, restarts per edit, because a fresh edit has not yet been refused and
     * should not inherit the ceiling the previous one climbed to.
     */
    private static SyncRetry.Budget budgetFor(long clientDeadlineMillis) {
        long remaining = Math.max(0, clientDeadlineMillis - System.currentTimeMillis());
        return CLIENT_RETRY.withDeadline(Duration.ofMillis(remaining)).begin();
    }

    /** What one client achieved, so fairness can be read as a spread rather than an average. */
    /**
     * @param opNanos   end-to-end time to land one edit, waiting and refusals included — what the user waits for
     * @param holdNanos duration of the <em>successful</em> {@code sync} call alone. This is the quantity the
     *                  30-second lease actually covers, and keeping it separate is not pedantry: the first
     *                  version of this benchmark compared the lease against {@code opNanos} and would have
     *                  reported a margin several times worse than the real one, because most of that time is
     *                  spent backing off <em>before</em> the lock is held, when no lease is running at all.
     */
    private record Outcome(int client, int successes, int attempts, int rejections, List<Long> opNanos,
                           List<Long> holdNanos) {}

    // ---- the deterministic finding: a sync that outlives its lease -------------------------------------------

    /**
     * A holder whose lease expires mid-sync loses the project to the next caller, and its commit is then refused.
     *
     * <h2>Why this is ungated and short when everything else here is a benchmark</h2>
     * This is the failure mode the 30-second lease implies, and it is a <em>correctness</em> characterization
     * rather than a performance one: it needs a lease shorter than the work, not a hundred clients. Driving
     * {@link LockManager#acquire(String, String, long, long)} with an explicit lease is the injectable seam the
     * class documents, so the whole thing runs in about a second instead of the thirty-one a real lease would
     * cost — and it establishes the mechanism the benchmark below then measures the <em>margin</em> against.
     *
     * <p>What it pins is that the failure is <b>safe</b>. The slow client does not corrupt anything and does not
     * commit against a project someone else now owns: it is refused, having done its merge work for nothing. That
     * is the right direction to fail, and it is also why the symptom at scale would be wasted work and churn
     * rather than a bad head — which is much harder to notice.
     */
    @Test
    void aSyncThatOutlivesItsLeaseIsRefusedRatherThanLettingTwoWritersIn() throws Exception {
        LockManager locks = new LockManager();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withLockManager(locks);
        GutenbergFixture fixture = GutenbergFixture.small(10);
        service.share(P, fixture.baseProject().copy(), log("seed"));

        long start = System.currentTimeMillis();
        LockToken slow = locks.acquire(P, "slow-client", 600, start); // a sync that will take longer than this
        assertTrue(locks.heldByOther(P, "other", start), "the slow client must actually hold the project");

        Thread.sleep(750); // the sync is still working; the lease is now gone

        long now = System.currentTimeMillis();
        LockToken next = locks.acquire(P, "next-client", 30_000, now);
        assertEquals("next-client", next.owner(),
                "an expired lease must be reclaimable, or a client that disappears blocks the project forever");

        // The slow client now finishes its merge and tries to commit under a lock it no longer holds.
        CheckoutResult co = service.checkout(P);
        CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                () -> service.commit(P, Branch.DEFAULT, co.version(), edit(fixture, "slow"), log("slow"),
                        "slow-client", null),
                "a client whose lease expired mid-sync committed anyway, so two writers were inside the section "
                        + "the sync lock exists to keep to one");
        assertTrue(refused.getMessage().contains("locked"),
                "the refusal must name the lock, not the base: the slow client's base is still head, so a "
                        + "stale-base message would send an operator to the wrong mechanism — " + refused.getMessage());

        locks.release(P, next);
        locks.release(P, slow); // a no-op: the store matches on token id, so a stale token releases nothing
    }

    // ---- the measurements -----------------------------------------------------------------------------------

    /**
     * One hundred clients, each landing {@link #EDITS_PER_CLIENT} edits through the <b>locked sync</b> path.
     *
     * <p>Reports the lease margin (30 s against the observed sync duration), the fairness spread, the lock
     * contention ratio, and the retry tax. Correctness is asserted — every client must land every edit — so a run
     * that starves someone fails rather than printing a bad number nobody reads.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void lockedSyncAtOneHundredClients() throws Exception {
        run("locked sync", true);
    }

    /**
     * The same hundred clients through the <b>optimistic</b> update-then-commit path, for the contrast: no lock,
     * so no starvation by lock and no lease to outlive — but every peer's commit invalidates every other client's
     * base, and the cost moves into the retry count.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void optimisticCommitAtOneHundredClients() throws Exception {
        run("optimistic update+commit", false);
    }

    private void run(String label, boolean locked) throws Exception {
        run(label, locked, 200);
    }

    private double run(String label, boolean locked, int books) throws Exception {
        PerformanceMetrics metrics = new PerformanceMetrics();
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider()).withMetrics(metrics);
        GutenbergFixture fixture = GutenbergFixture.small(books);
        Project seed = fixture.baseProject().copy();
        service.share(P, seed, log("seed"));
        // Targets come from the seeded model rather than a guessed naming scheme: each client edits a distinct
        // real element, so what is measured is contention on the project and not merge-conflict resolution.
        List<ModelElementId> targets = new ArrayList<>();
        for (ModelElementId id : seed.elementIds()) {
            targets.add(id);
        }

        CountDownLatch ready = new CountDownLatch(CLIENTS);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger failed = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(CLIENTS);
        List<Future<Outcome>> futures = new ArrayList<>(CLIENTS);
        long wall;
        try {
            for (int i = 0; i < CLIENTS; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return locked ? lockedClient(service, index, targets, failed)
                            : optimisticClient(service, index, targets, failed);
                }));
            }
            ready.await(60, TimeUnit.SECONDS);
            long t0 = System.nanoTime();
            go.countDown();
            List<Outcome> outcomes = new ArrayList<>(CLIENTS);
            for (Future<Outcome> f : futures) {
                outcomes.add(f.get(10, TimeUnit.MINUTES));
            }
            wall = System.nanoTime() - t0;
            double worstMs = report(label + " @ " + books + " books", outcomes, metrics, wall, locked);
            assertEquals(0, failed.get(), "clients that could not land their edits within " + DEADLINE_MILLIS
                    + " ms: " + failed.get() + " of " + CLIENTS + " — at this width the path under test "
                    + "does not converge, which is a liveness failure and not a slow one");
            return worstMs;
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * The lease margin across model sizes — the trend, because a single point does not answer the question.
     *
     * <p>The 30-second lease is only a risk if a sync can approach it, and sync cost scales with the model the
     * merge has to walk. One measurement at one size says nothing about a deployment at another; the slope does.
     * Reported as headroom (lease ÷ worst observed sync) at each size, so the size at which headroom reaches 1
     * can be read off rather than guessed at.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void leaseMarginAcrossModelSizes() throws Exception {
        int[] sizes = {200, 1_000, 5_000};
        double[] worst = new double[sizes.length];
        double[] lockedWall = new double[sizes.length];
        double[] optimisticWall = new double[sizes.length];
        for (int i = 0; i < sizes.length; i++) {
            long t = System.nanoTime();
            worst[i] = run("locked sync", true, sizes[i]);
            lockedWall[i] = (System.nanoTime() - t) / 1e9;
            t = System.nanoTime();
            run("optimistic update+commit", false, sizes[i]);
            optimisticWall[i] = (System.nanoTime() - t) / 1e9;
        }
        System.out.printf("%n=== locked vs optimistic, %d clients x %d edits ===%n", CLIENTS, EDITS_PER_CLIENT);
        System.out.printf("  %8s  %12s  %12s  %s%n", "elements", "locked (s)", "optimistic", "locked cost");
        for (int i = 0; i < sizes.length; i++) {
            double ratio = lockedWall[i] / Math.max(0.001, optimisticWall[i]);
            // "slower" is printed only when it is: at 5,000 elements the locked path finishes first, and a
            // hard-coded label would have reported "0.5x slower" for a path that was twice as fast.
            System.out.printf("  %,8d  %12.2f  %12.2f  %.1fx %s%n", sizes[i], lockedWall[i], optimisticWall[i],
                    ratio >= 1 ? ratio : 1 / ratio, ratio >= 1 ? "slower" : "FASTER");
        }
        System.out.printf("%n=== lease headroom vs model size (%d clients, 30,000 ms lease) ===%n", CLIENTS);
        for (int i = 0; i < sizes.length; i++) {
            System.out.printf("  %,6d elements   worst sync %8.2f ms   headroom %,8.0fx%n",
                    sizes[i], worst[i], 30_000 / Math.max(0.001, worst[i]));
        }
        for (int i = 0; i < sizes.length; i++) {
            assertTrue(worst[i] < 30_000,
                    "at " + sizes[i] + " elements the worst sync took " + worst[i] + " ms, which is past the "
                            + "30,000 ms lease: a sync that slow loses the project mid-flight and is refused at "
                            + "commit, so the lock stops providing the exclusivity it exists for");
        }
    }

    /** One client's whole run through {@code sync}: retry on an unavailable lock, count what it cost. */
    private Outcome lockedClient(RepositoryService service, int index, List<ModelElementId> targets,
                                 AtomicInteger failed) {
        String id = "c" + index;
        CheckoutResult co = service.checkout(P);
        ProjectSpace space = new ProjectSpace(P, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        SynchronizationController sync = new SynchronizationController(
                service, space, Branch.DEFAULT, new FineGrainedConflictDetection(), id);

        List<Long> opNanos = new ArrayList<>();
        List<Long> holdNanos = new ArrayList<>();
        int successes = 0;
        int attempts = 0;
        int rejections = 0;
        long deadline = System.currentTimeMillis() + DEADLINE_MILLIS;
        for (int edit = 0; edit < EDITS_PER_CLIENT; edit++) {
            boolean landed = false;
            SyncRetry.Budget budget = budgetFor(deadline);
            long editStart = System.nanoTime();
            while (!landed && budget.mayAttempt()) {
                attempts++;
                budget.attempted();
                if (!space.hasPendingOperations()) {
                    recorder.setAttribute(targets.get(index % targets.size()), "f" + index + "-" + edit, "v" + edit);
                }
                try {
                    long held = System.nanoTime();
                    SyncResult result = sync.sync(log(id));
                    long heldFor = System.nanoTime() - held;
                    landed = result.status() != SyncResult.Status.CONFLICT;
                    if (landed) {
                        holdNanos.add(heldFor); // acquire -> release: the window the lease has to cover
                        // Timed end to end, refusals and waiting included: what the user waits for is the edit
                        // landing, not the one call that happened to succeed.
                        opNanos.add(System.nanoTime() - editStart);
                    }
                } catch (LockUnavailableException busy) {
                    rejections++;
                    if (!budget.pause()) {
                        break;
                    }
                }
            }
            if (landed) {
                successes++;
            }
        }
        if (successes < EDITS_PER_CLIENT) {
            failed.incrementAndGet();
        }
        space.close();
        return new Outcome(index, successes, attempts, rejections, opNanos, holdNanos);
    }

    /** The same client through optimistic update-then-commit, where the cost is retries rather than waiting. */
    private Outcome optimisticClient(RepositoryService service, int index, List<ModelElementId> targets,
                                     AtomicInteger failed) {
        String id = "c" + index;
        CheckoutResult co = service.checkout(P);
        ProjectSpace space = new ProjectSpace(P, co.project(), co.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        SynchronizationController sync = new SynchronizationController(
                service, space, Branch.DEFAULT, new FineGrainedConflictDetection(), id);

        List<Long> opNanos = new ArrayList<>();
        int successes = 0;
        int attempts = 0;
        int rejections = 0;
        long deadline = System.currentTimeMillis() + DEADLINE_MILLIS;
        for (int edit = 0; edit < EDITS_PER_CLIENT; edit++) {
            boolean landed = false;
            SyncRetry.Budget budget = budgetFor(deadline);
            long editStart = System.nanoTime();
            while (!landed && budget.mayAttempt()) {
                attempts++;
                budget.attempted();
                if (!space.hasPendingOperations()) {
                    recorder.setAttribute(targets.get(index % targets.size()), "f" + index + "-" + edit, "v" + edit);
                }
                sync.update();
                CommitResult result = sync.commit(log(id));
                if (result.isCommitted()) {
                    landed = true;
                    opNanos.add(System.nanoTime() - editStart);
                } else {
                    rejections++;
                    // The SAME policy a refused lock gets in lockedClient — literally the same SyncRetry, not a
                    // second copy of its schedule. Without it this path is retried by an aggressive client and the
                    // locked path by a polite one, and every comparison between the two in this class inherits the
                    // difference rather than measuring the protocols.
                    if (!budget.pause()) {
                        break;
                    }
                }
            }
            if (landed) {
                successes++;
            }
        }
        if (successes < EDITS_PER_CLIENT) {
            failed.incrementAndGet();
        }
        space.close();
        return new Outcome(index, successes, attempts, rejections, opNanos, List.of());
    }

    // ---- reporting ------------------------------------------------------------------------------------------

    private double report(String label, List<Outcome> outcomes, PerformanceMetrics metrics, long wallNanos,
                          boolean locked) {
        List<Long> all = new ArrayList<>();
        List<Long> holds = new ArrayList<>();
        int successes = 0;
        int attempts = 0;
        int rejections = 0;
        int minSuccess = Integer.MAX_VALUE;
        int maxSuccess = 0;
        int minAttempts = Integer.MAX_VALUE;
        int maxAttempts = 0;
        for (Outcome o : outcomes) {
            all.addAll(o.opNanos());
            holds.addAll(o.holdNanos());
            successes += o.successes();
            attempts += o.attempts();
            rejections += o.rejections();
            minSuccess = Math.min(minSuccess, o.successes());
            maxSuccess = Math.max(maxSuccess, o.successes());
            minAttempts = Math.min(minAttempts, o.attempts());
            maxAttempts = Math.max(maxAttempts, o.attempts());
        }
        Collections.sort(all);
        Collections.sort(holds);
        double wallSec = wallNanos / 1e9;

        System.out.printf("%n=== %s: %d clients x %d edits on one project ===%n", label, CLIENTS, EDITS_PER_CLIENT);
        System.out.printf("  wall clock                 %8.2f s%n", wallSec);
        System.out.printf("  landed edits               %,8d   (%,.0f/s)%n", successes, successes / wallSec);
        System.out.printf("  attempts per landed edit   %8.2f   (%,d attempts, %,d refusals)%n",
                attempts / (double) Math.max(1, successes), attempts, rejections);
        System.out.printf("  time to land one edit  p50 %8.2f ms   p95 %8.2f ms   p99 %8.2f ms   max %8.2f ms%n",
                ms(pct(all, 50)), ms(pct(all, 95)), ms(pct(all, 99)), ms(all.get(all.size() - 1)));
        System.out.printf("  fairness: landed edits per client   min %d, max %d%n", minSuccess, maxSuccess);
        System.out.printf("            attempts per client       min %,d, max %,d  (%.1fx spread)%n",
                minAttempts, maxAttempts, maxAttempts / (double) Math.max(1, minAttempts));
        System.out.printf("  server: commits %,d, stale-base rejections %,d (%.1f%%)%n",
                metrics.commits(), metrics.staleBaseRejections(), 100 * metrics.staleBaseRejectionRatio());
        if (locked) {
            System.out.printf("  lock:   granted %,d, refused %,d (%.1f%% contention), stale breaks %,d%n",
                    metrics.lockAcquiresGranted(), metrics.lockAcquiresRejected(),
                    100 * metrics.lockContentionRatio(), metrics.lockStaleBreaks());
            System.out.printf("  lock HELD per sync     p50 %8.2f ms   p95 %8.2f ms   p99 %8.2f ms   max %8.2f ms%n",
                    ms(pct(holds, 50)), ms(pct(holds, 95)), ms(pct(holds, 99)), ms(holds.get(holds.size() - 1)));
            double worstHeldMs = ms(holds.get(holds.size() - 1));
            System.out.printf("  LEASE MARGIN: 30,000 ms lease vs %.2f ms longest hold = %,.0fx headroom%n",
                    worstHeldMs, 30_000 / Math.max(0.001, worstHeldMs));
            return worstHeldMs;
        }
        return ms(all.get(all.size() - 1));
    }

    private static double ms(double nanos) {
        return nanos / 1e6;
    }

    private static long pct(List<Long> sorted, int p) {
        return sorted.get(Math.min(sorted.size() - 1, (int) ((p / 100.0) * sorted.size())));
    }

    // ---- fixtures -------------------------------------------------------------------------------------------

    private com.humanfactor.emf.repository.change.ChangePackage edit(GutenbergFixture fixture, String who) {
        Project base = fixture.baseProject();
        ModelElementId any = base.elementIds().iterator().next();
        return new com.humanfactor.emf.repository.change.ChangePackage(List.of(
                new com.humanfactor.emf.repository.operation.AttributeOperation(any, "title", null, who)),
                log(who));
    }

    private LogMessage log(String who) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000), who + " edit");
    }
}
