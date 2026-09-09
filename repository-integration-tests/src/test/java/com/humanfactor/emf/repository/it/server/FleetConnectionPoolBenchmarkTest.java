package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The fleet against a sized connection pool</b> — the question the in-process 100-client benchmark deliberately
 * did not answer, and the one where the answer is a cliff rather than a curve.
 *
 * <h2>The nesting that makes pool size a correctness parameter, not a tuning one</h2>
 * {@link JdbcCommitCoordinator#inCriticalSection} borrows a connection, opens a transaction, takes a
 * {@code SELECT … FOR UPDATE} row lock on the project's latch row, and holds all three across the entire commit
 * body. The body then borrows <em>more</em> connections from the same {@code DataSource}, because
 * {@link JdbcPersistenceProvider} opens one per statement group. So every committing thread holds one connection
 * while requiring a second.
 *
 * <p>That is the textbook shape for a resource deadlock, and the prediction written here before the run said so:
 * with {@code W} threads inside the section and a pool of {@code N}, all {@code W} hold a connection, one holds
 * the row lock and needs a second, and if {@code W ≥ N} nothing can ever release one — "the fleet stops,
 * permanently, not slowly."
 *
 * <h2>What actually happens, which is not that</h2>
 * Measured at 100 writers over a 4-node fleet, it is a <b>collapse</b>, not a deadlock, and the distinction is the
 * whole operational story:
 *
 * <ul>
 *   <li><b>Pool 8 and 16</b> — real exhaustion: 69 and 32 writers respectively gave up on a borrow that waited the
 *       full 5-second timeout. Progress does not stop (9 and 38 of 300 edits still land), because a borrow timeout
 *       breaks the cycle before it can close. A production pool's own borrow timeout does the same thing, which is
 *       why the predicted permanent deadlock is not reachable in any deployment that sets one.</li>
 *   <li><b>Pool 32 and 64</b> — <em>no</em> borrow timeouts at all, and yet the run still cannot finish: 49 and
 *       118 of 300 edits in 90 seconds, against 0.7 seconds when the pool is adequate. Borrows wait seconds
 *       (4,005 ms and 2,012 ms at the maximum) without ever failing. This is the dangerous band, because every
 *       health signal a pool exposes looks fine — no errors, no timeouts, nothing exhausted — while throughput is
 *       down by roughly five hundred times.</li>
 *   <li><b>Pool 128 and 256</b> — clean: 300 of 300, no waits at all, peak concurrent connections 99 and 86.</li>
 * </ul>
 *
 * <p>The shape is a cliff between 64 and 128 for 100 writers, and peak usage says why: the fleet wants close to
 * one connection per concurrent writer <em>plus</em> headroom for the nested second borrow. A pool sized at or
 * below the writer count does not degrade gracefully into it.
 *
 * <h2>What is asserted, and what is left as a measurement</h2>
 * Only that a pool comfortably above the writer count completes cleanly. The cliff's exact location is a function
 * of how many connections a commit body opens — an implementation detail that may legitimately change — and the
 * collapse band is a throughput observation on one machine, so pinning either as a threshold would produce a test
 * that fails for being run somewhere else. The numbers above are the finding; the assertion guards the shape.
 */
class FleetConnectionPoolBenchmarkTest {

    private static final String P = "shared";
    private static final int WRITERS = 100;
    private static final int EDITS_PER_WRITER = 3;
    private static final long BORROW_TIMEOUT_MILLIS = 5_000;
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    /** One pool size's result: everything needed to tell "slow" from "stopped". */
    private record Sized(int poolSize, boolean completed, int landed, int refused, int poolFailures,
                         double wallSeconds, long waits, long timeouts, double maxWaitMillis, int peakInUse) {}

    /**
     * The sweep: hold the writers at 100 and vary the pool.
     *
     * <p>Sizes are chosen around the writer count rather than as round numbers, because the predicted cliff is a
     * function of it. A pool far below the writers should stop; a pool comfortably above should not.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void theFleetAgainstASizedConnectionPool() throws Exception {
        int[] sizes = {8, 16, 32, 64, 128, 256};
        List<Sized> results = new ArrayList<>();
        for (int size : sizes) {
            results.add(runWithPool(size, 4));
        }

        System.out.printf("%n=== fleet of 4 nodes, %d concurrent writers, one project ===%n", WRITERS);
        System.out.printf("  %5s  %9s  %9s  %9s  %9s  %8s  %9s  %9s  %s%n",
                "pool", "completed", "landed", "stale-base", "pool-fail", "waits", "timeouts", "max wait",
                "peak used");
        for (Sized r : results) {
            System.out.printf("  %5d  %9s  %4d/%-4d  %9d  %9d  %8d  %9d  %7.0f ms  %d%n",
                    r.poolSize(), r.completed() ? "yes" : "NO",
                    r.landed(), WRITERS * EDITS_PER_WRITER, r.refused(), r.poolFailures(),
                    r.waits(), r.timeouts(), r.maxWaitMillis(), r.peakInUse());
        }
        System.out.printf("  (stale-base = optimistic retries, the healthy cost of contention; pool-fail = "
                + "writers that gave up because a borrow timed out)%n");

        Sized generous = results.get(results.size() - 1);
        assertTrue(generous.completed() && generous.poolFailures() == 0,
                "a pool of " + generous.poolSize() + " for " + WRITERS + " writers could not complete: "
                        + generous.landed() + " of " + (WRITERS * EDITS_PER_WRITER) + " edits landed with "
                        + generous.timeouts() + " borrow timeouts. If even a pool well above the writer count "
                        + "exhausts, the commit path is holding connections for longer than one per writer and "
                        + "the arithmetic in this class's header is wrong about the shape, not just the number");
    }

    /**
     * A single point: does a fleet on a pool of {@code poolSize} get 100 writers through, and at what cost?
     *
     * <p>Every failure mode is caught and counted rather than thrown, because the interesting output of a run that
     * cannot complete is <em>how</em> it failed to — a report saying "0 landed, 300 borrow timeouts" is the
     * finding, and an exception escaping to the runner would replace it with a stack trace.
     */
    private Sized runWithPool(int poolSize, int nodes) throws Exception {
        JdbcDataSource raw = new JdbcDataSource();
        raw.setURL("jdbc:h2:mem:pool" + poolSize + "_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        BoundedPool pool = new BoundedPool(raw, poolSize, BORROW_TIMEOUT_MILLIS);

        List<RepositoryService> fleet = new ArrayList<>(nodes);
        for (int i = 0; i < nodes; i++) {
            fleet.add(new RepositoryService(new JdbcPersistenceProvider(pool))
                    .withCommitCoordinator(new JdbcCommitCoordinator(pool)));
        }
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(BOOK, "Book"));
        fleet.get(0).share(P, seed, log("seed"));

        LongAdder landed = new LongAdder();
        LongAdder refused = new LongAdder();
        LongAdder poolFailures = new LongAdder();
        AtomicInteger stillRunning = new AtomicInteger(WRITERS);
        CountDownLatch ready = new CountDownLatch(WRITERS);
        CountDownLatch go = new CountDownLatch(1);

        ExecutorService threads = Executors.newFixedThreadPool(WRITERS);
        boolean completed;
        double wallSeconds;
        try {
            List<Future<?>> futures = new ArrayList<>(WRITERS);
            for (int w = 0; w < WRITERS; w++) {
                int writer = w;
                RepositoryService node = fleet.get(w % nodes);
                futures.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        writeEdits(node, writer, landed, refused, poolFailures);
                    } finally {
                        stillRunning.decrementAndGet();
                    }
                    return null;
                }));
            }
            ready.await(60, TimeUnit.SECONDS);
            long t0 = System.nanoTime();
            go.countDown();
            completed = true;
            for (Future<?> f : futures) {
                try {
                    // Generous but finite: a deadlocked fleet must end the run as a reported failure rather than
                    // hanging the build, and 90 s is far past anything a healthy pool of this size needs.
                    f.get(90, TimeUnit.SECONDS);
                } catch (java.util.concurrent.TimeoutException stuck) {
                    completed = false;
                } catch (java.util.concurrent.ExecutionException e) {
                    completed = false;
                }
            }
            wallSeconds = (System.nanoTime() - t0) / 1e9;
        } finally {
            threads.shutdownNow();
        }
        return new Sized(poolSize, completed, (int) landed.sum(), (int) refused.sum(), (int) poolFailures.sum(),
                wallSeconds, pool.waits(), pool.timeouts(), pool.maxWaitMillis(), pool.peakInUse());
    }

    /**
     * One writer's edits through the optimistic path, retrying a stale base against a moving head.
     *
     * <p>Optimistic rather than locked because the subject is the <em>commit latch</em> and the connections it
     * holds, and the sync lock would serialize writers before they ever reached it — hiding the very contention
     * being measured behind a different queue.
     */
    private void writeEdits(RepositoryService node, int writer, LongAdder landed, LongAdder refused,
                            LongAdder poolFailures) {
        for (int edit = 0; edit < EDITS_PER_WRITER; edit++) {
            for (int attempt = 0; attempt < 50; attempt++) {
                try {
                    VersionId head = node.headOf(P, Branch.DEFAULT);
                    ChangePackage cp = new ChangePackage(
                            List.<AbstractOperation>of(new AttributeOperation(
                                    BOOK, "f" + writer + "-" + edit, null, "v")),
                            log("w" + writer));
                    node.commit(P, Branch.DEFAULT, head, cp, log("w" + writer), "w" + writer, null);
                    landed.increment();
                    break;
                } catch (CommitRejectedException staleOrLocked) {
                    refused.increment(); // another writer moved head first: retry against the new one
                } catch (RuntimeException e) {
                    // A pool exhaustion surfaces here, wrapped by whichever layer borrowed the connection.
                    if (mentionsPool(e)) {
                        poolFailures.increment();
                        return; // this writer is done; the run will report the fleet could not carry the load
                    }
                    throw e;
                }
            }
        }
    }

    /** Whether a failure's cause chain is a borrow timeout, so pool exhaustion is not miscounted as a defect. */
    private static boolean mentionsPool(Throwable failure) {
        for (Throwable t = failure; t != null; t = t.getCause()) {
            if (t instanceof BoundedPool.PoolExhausted) {
                return true;
            }
            if (t.getMessage() != null && t.getMessage().contains("exhausted")) {
                return true;
            }
        }
        return false;
    }

    private LogMessage log(String who) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000), who + " edit");
    }
}
