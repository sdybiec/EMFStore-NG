package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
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
 * Measured at 100 writers over a 4-node fleet, the optimistic path <b>collapses</b> rather than deadlocking, and
 * the distinction is the whole operational story:
 *
 * <ul>
 *   <li><b>Pool 8 and 16</b> — real exhaustion: writers give up on borrows that wait the full 5-second timeout.
 *       Progress does not stop entirely, because a borrow timeout breaks the cycle before it can close. A
 *       production pool's own borrow timeout does the same, which is why the predicted permanent deadlock is not
 *       reachable in any deployment that sets one.</li>
 *   <li><b>Pool 32 and 64</b> — <em>no</em> borrow timeouts at all, and the run still cannot finish: roughly 120
 *       of 300 edits in 90 seconds against 0.2 seconds when the pool is adequate. Borrows wait seconds without
 *       ever failing. This is the dangerous band, because every health signal a pool exposes looks fine while
 *       throughput is down by three orders of magnitude.</li>
 *   <li><b>Pool 128 and 256</b> — clean: 300 of 300 at ~1,450 edits/s, peak concurrent connections 79–97.</li>
 * </ul>
 *
 * <h2>The locked path, and the assumption that excluding it was hiding</h2>
 * This benchmark originally measured only the optimistic path, and said so on the grounds that the sync lock
 * "would serialize writers before they ever reached the latch, hiding the very contention being measured behind a
 * different queue". That reasoning was mechanically right and exactly backwards as a decision: the serialization
 * is not noise obscuring the finding, it <em>is</em> a finding, and a large one.
 *
 * <p>With a fleet-wide {@link JdbcLockStore} lock held around each commit, the same 100 writers complete
 * <b>300 of 300 at every pool size, including 8</b>. Peak concurrent connections sit at 8–14 no matter how many
 * are available, because the lock admits one writer to the critical section at a time and connection demand is
 * therefore bounded by the lock rather than by the writer count. The optimistic path's demand scales with writers;
 * the locked path's is flat.
 *
 * <p>The trade is then not the one the previous benchmark reported. Locked sync is slower at a generous pool
 * (~900 edits/s against ~1,450) but it degrades gracefully all the way down to a pool of 8, where the optimistic
 * path has already fallen over. At fleet scale that bounded demand is arguably worth more than the throughput:
 * one is a number you can size for, the other is a cliff with no warning signal in front of it.
 *
 * <h2>The sizing rule, from the inverse sweep</h2>
 * Fixing the pool at 32 and varying the writers gives the number an operator can actually use, because pool size
 * is chosen once from a config file and writer count is whoever is working this morning. The boundary is sharp
 * and it is not approximate:
 *
 * <pre>
 *   writers   optimistic          locked         peak connections (optimistic)
 *         8   completed 24/24     completed       9
 *        16   completed 48/48     completed      17
 *        24   completed 72/72     completed      24
 *        32   completed 96/96     completed      30
 *        48   COLLAPSED 104/144   completed      32  (pinned at the ceiling)
 *        64   COLLAPSED 111/192   completed      32
 *       100   COLLAPSED 129/300   completed      32
 * </pre>
 *
 * <p>Peak concurrent connections tracks the writer count almost one for one — 9 for 8, 17 for 16, 24 for 24,
 * 30 for 32 — which is the mechanism stated plainly: on the optimistic path <b>each concurrent writer needs about
 * one connection of its own</b>, so the pool must be at least the writer count and there is essentially no margin.
 * It works right up to writers = pool and stops immediately past it.
 *
 * <p>The locked path carries 100 writers on a pool of 32 with peak usage of 7 for most of the range, rising only
 * as lock-store traffic grows. Its throughput also <em>climbs</em> with writer count (74 to 781 edits/s from 8 to
 * 100 writers) where the optimistic path peaks at 595 and then cannot finish at all. The two sweeps agree: the
 * lock converts connection demand from a function of the writer count into a constant.
 *
 * <h2>Node count is not a variable in any of this</h2>
 * The first two sweeps held the fleet at four nodes, which quietly assumed fleet width did not enter the
 * connection story. Fixing the pool at 32 and the writers at 24 and sweeping nodes from 1 to 16 says it does not:
 *
 * <pre>
 *   nodes   optimistic edits/s   peak conns   refusals      locked edits/s   peak conns   refusals
 *       1   1,433               25            483           1,126            7             152
 *       2   1,810               25            538           1,318            5             146
 *       4   1,734               25          1,225           1,363            6             128
 *       8   1,741               25          1,231           1,412            6             136
 *      16   1,429               25          1,343           1,232            6             136
 * </pre>
 *
 * <p><b>Peak connections does not move at all</b> — 25 on the optimistic path and 5–7 on the locked one, identical
 * from one node to sixteen. Connection demand is a function of concurrent writers, never of fleet width, so the
 * sizing rule above survives scaling out and a deployment that adds nodes does not have to re-tune its pool.
 *
 * <p>Throughput is flat too, with the three-run ranges overlapping across every node count: nodes add no commit
 * capacity on a hot project, which is what {@code FleetThroughputBenchmarkTest} finds by a different route.
 *
 * <p>The one thing that <em>does</em> move is optimistic refusals, from 483 at one node to 1,343 at sixteen —
 * roughly a threefold rise in stale-base churn as more nodes race the same latch row for the same head. Locked
 * refusals stay flat at ~140, because the lock serializes writers before they can race. So widening the fleet
 * makes the optimistic path work harder for the same output while the locked path is indifferent to it.
 *
 * <h2>Model size does not move it either</h2>
 * Every sweep above ran against a <b>one-element</b> seed, which made the commit body almost free — convenient
 * for isolating connection contention, and a poor model of a deployment. It also left the one thing untested that
 * could have overturned the sizing rule: the commit body runs <em>inside</em> the connection the coordinator
 * holds, so if a bigger model held it longer and thereby raised the number held at once, "pool ≥ writers" would be
 * necessary but not sufficient and the threshold would drift with model size. Pool 32, 24 writers, 4 nodes:
 *
 * <pre>
 *   elements   optimistic edits/s   peak conns   refusals    locked edits/s   peak conns   refusals
 *          1   1,081               25              220        737            5              160
 *        200     600               25              367        456            6              174
 *      1,000     194               25              721        185            5              289
 *      5,000      43               25              510         39            5              999
 * </pre>
 *
 * <p><b>Peak connections is flat again</b> — 25 optimistic, 5–6 locked, unchanged across a 5,000-fold range of
 * model size. Holding the connection longer does not mean holding more of them, so the sizing rule depends on the
 * writer count alone: not on pool size, not on fleet width, and not on how big the model is. That is the useful
 * result, because it is the one an operator can act on without knowing anything about the content.
 *
 * <p>What model size does cost is throughput, on both paths and by roughly the same factor: about 25× slower from
 * 1 to 5,000 elements. Note that the optimistic path's advantage <em>narrows</em> as the model grows — 1.47× at
 * one element, 1.10× at five thousand — because the commit body starts to dominate the contention it was winning
 * on. Combined with the lock's flat connection demand, there is progressively less reason to prefer the optimistic
 * path as models get realistic.
 *
 * <h2>Change-package size: the one axis that buys anything</h2>
 * Every sweep above committed a single operation at a time, which is the least realistic thing about them — a
 * client that has been offline reconnects with a batch, and the batch is the unit the protocol was designed
 * around. Holding the <em>commit count</em> fixed and varying only the payload (pool 32, 24 writers, 4 nodes,
 * 200 elements):
 *
 * <pre>
 *   ops/commit   optimistic commits/s   ops/s    peak     locked commits/s   ops/s    peak
 *            1   344                      344      25     441                  441       7
 *            5   532                    2,659      25     438                2,191       5
 *           20   391                    7,820      25     339                6,776       5
 *          100   133                   13,269      25     133               13,273       5
 * </pre>
 *
 * <p>Peak connections is flat for the fifth time — 25 optimistic, 5–7 locked, whatever the package size. That
 * completes the picture: connection demand answers to the concurrent writer count and to nothing else this
 * benchmark can vary.
 *
 * <p>The throughput result is the practical one. A hundredfold larger package costs only about 2.6× the commit
 * rate, so <b>operations landed per second rises roughly 39× on the optimistic path and 30× under the lock</b>.
 * Set against that, the choice of sync path is worth at most ~1.5× — and at 100 operations per commit the two are
 * indistinguishable (133 commits/s each, 13,269 against 13,273 ops/s), because the commit body has come to
 * dominate the contention the optimistic path was winning on.
 *
 * <p>So the ordering of levers, measured rather than assumed: <b>batch size first, by a wide margin; sync path a
 * distant second, and only while packages are small.</b> A deployment tuning the second before the first is
 * optimizing the term that stops mattering as soon as clients behave realistically.
 *
 * <p>(At one operation per commit the locked path reads as faster here, 441 against 344. The three-run ranges
 * overlap heavily — 250–459 against 281–505 — so that is noise, not a reversal of the earlier sweeps.)
 *
 * <h2>WITHDRAWN: "the lock converts connection demand into a constant"</h2>
 * The tables above show locked demand flat at 5–7 connections whatever the pool, the fleet width, the model size
 * or the package size, and four commits concluded from them that the sync lock bounds connection demand
 * independently of the writer count. <b>That conclusion is an artefact of H2 and does not hold on a real
 * datastore.</b>
 *
 * <p>Measured on PostgreSQL over TCP by {@code PostgresLatencyBenchmarkTest}, the same fleet with 24 writers
 * peaks at <b>25</b> connections under the lock — the same as the optimistic path, not 5–7. The mechanism is that
 * {@code JdbcLockStore.tryAcquire} is itself a transaction: a {@code SELECT … FOR UPDATE}, a write and a commit.
 * Every writer <em>contending</em> for the lock holds a pool connection for the duration of its own acquire
 * attempt, even though only one of them wins and enters the critical section. The lock serializes the section it
 * guards; it does not serialize the queue in front of it.
 *
 * <p>On an in-memory database that acquire window is microseconds, so contenders essentially never overlap and
 * the measurement shows the one winner. On a database with real latency and real fsyncs the window is the
 * dominant term, and all 24 contenders hold connections at once. The flat rows above are correct about H2 and
 * were wrong as a statement about the design.
 *
 * <p>What survives, and is now asserted on <em>both</em> paths in both benchmarks: <b>peak connection demand
 * tracks the concurrent writer count</b>, on either path, at any pool size, fleet width, model size, package size
 * or network distance. That is the sizing rule, and it is simpler than the two-tier story it replaces — the pool
 * needs a connection per concurrent writer regardless of which sync path the clients use.
 *
 * <h2>What the locked measurement is, exactly</h2>
 * Lock acquisition around the same {@code commit} call, with the same retry structure — not a full client
 * {@code sync}, which would add a {@code ProjectSpace}, a checkout and a merge, and put that cost inside numbers
 * meant to be about connections. It is the same <em>resource</em> shape, which is what the pool question turns on,
 * and holding everything else identical is what makes the two tables comparable.
 *
 * <h2>What is asserted, and what is left as a measurement</h2>
 * Only that a pool comfortably above the writer count completes cleanly, on both paths. The cliff's exact location
 * is a function of how many connections a commit body opens — an implementation detail that may legitimately
 * change — and the collapse band is a throughput observation on one machine, so pinning either as a threshold
 * would produce a test that fails for being run somewhere else. The numbers are the finding; the assertion guards
 * the shape.
 */
class FleetConnectionPoolBenchmarkTest {

    private static final String P = "shared";
    private static final int WRITERS = 100;
    private static final int EDITS_PER_WRITER = 3;
    private static final long BORROW_TIMEOUT_MILLIS = 5_000;
    /**
     * How long a writer keeps trying before giving up, and why it is wall-clock rather than a bare attempt count.
     *
     * <p>The model-size sweep first ran with a flat 50-attempt cap and reported 230 of 240 edits landed under the
     * lock at 5,000 elements — ten edits lost, with the run still reported as completed because the assertion only
     * checked that no thread hung and no borrow timed out. Both halves of that were wrong. The lost edits were the
     * harness giving up, not the fleet failing: at that model size a commit costs tens of milliseconds, lock
     * contention is high, and 50 attempts of backoff is a couple of seconds against a run that needs six. A real
     * client retries until it succeeds or its user stops caring, which is a duration, not a count.
     */
    /**
     * How long one edit may keep retrying before its writer gives up.
     *
     * <p>Raised from 60 s to 180 s when server-mode H2 was measured: at 24 writers the locked path there runs at
     * roughly 1.5 commits/s across the fleet, so a writer waiting its turn behind 23 others legitimately waits
     * tens of seconds for a single edit, and a handful were timing out. That produced a 115-of-120 shortfall
     * strictly below the pool size — which reads as a system limit and was the deadline.
     *
     * <p>The deadline exists to tell "slow" from "stuck", so it has to sit well above the slowest substrate's
     * honest waiting time or it stops measuring the system and starts measuring itself. It costs nothing on the
     * fast substrates, where every sweep finishes in under a second; it only lengthens how long a genuinely
     * wedged run takes to be reported as wedged.
     */
    private static final long WRITER_DEADLINE_MILLIS = 180_000;
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    /** One pool size's result: everything needed to tell "slow" from "stopped". */
    /**
     * @param lockRefusals   {@code LockUnavailableException}: the sync lock was already held by another writer.
     *                       Acquisition never blocks, so a contender is told no immediately and backs off.
     * @param commitRejects  {@code CommitRejectedException}: the <em>commit</em> was refused — a stale base, or
     *                       the project locked by someone else. Kept separate from the above because on the
     *                       locked path they mean opposite things. A lock refusal is the mechanism working; a
     *                       commit rejection under a held lock would mean head moved while this writer owned the
     *                       project, which is the one thing the lock exists to prevent.
     */
    private record Sized(int poolSize, int writers, int editsPerWriter, boolean completed, int landed,
                         int lockRefusals, int commitRejects, int poolFailures, double wallSeconds, long waits,
                         long timeouts, double maxWaitMillis, int peakInUse) {

        /** The two together, for the tables that predate the split and report one contention figure. */
        int refused() {
            return lockRefusals + commitRejects;
        }
    }

    /** Which write path a sweep row used — the one variable that changes between the two tables. */
    private enum Path { OPTIMISTIC, LOCKED }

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
        List<Sized> optimistic = new ArrayList<>();
        List<Sized> locked = new ArrayList<>();
        for (int size : sizes) {
            optimistic.add(runWithPool(size, 4, Path.OPTIMISTIC));
            locked.add(runWithPool(size, 4, Path.LOCKED));
        }
        table("optimistic update+commit", optimistic);
        table("locked sync (fleet-wide JdbcLockStore)", locked);

        System.out.printf("%n=== does the sync lock relieve the pool? ===%n");
        System.out.printf("  %5s  %22s  %22s%n", "pool", "optimistic", "locked");
        for (int i = 0; i < sizes.length; i++) {
            Sized o = optimistic.get(i);
            Sized l = locked.get(i);
            System.out.printf("  %5d  %10s %4d/%-4d   %10s %4d/%-4d%n",
                    sizes[i], o.completed() ? "completed" : "COLLAPSED", o.landed(), o.writers() * EDITS_PER_WRITER,
                    l.completed() ? "completed" : "COLLAPSED", l.landed(), l.writers() * EDITS_PER_WRITER);
        }

        for (List<Sized> sweep : List.of(optimistic, locked)) {
            Sized generous = sweep.get(sweep.size() - 1);
            assertTrue(generous.completed() && generous.poolFailures() == 0,
                    "a pool of " + generous.poolSize() + " for " + WRITERS + " writers could not complete: "
                            + generous.landed() + " of " + (generous.writers() * EDITS_PER_WRITER) + " edits landed with "
                            + generous.timeouts() + " borrow timeouts. If even a pool well above the writer count "
                            + "exhausts, the commit path holds connections for longer than one per writer and this "
                            + "class's header is wrong about the shape, not just the number");
        }
    }

    /**
     * The complementary sweep: fix the pool and vary the writers, which is the direction a deployment actually
     * moves in.
     *
     * <p>Pool size is chosen once, at deploy time, from a config file. Writer count is whoever happens to be
     * working this morning. So the operationally useful question is not "how big a pool does 100 writers need"
     * but its inverse — <b>given the pool I have, how many concurrent writers can I carry before the optimistic
     * path stops working?</b> That is the number an operator can hold against a user count, and it is the one
     * this sweep produces.
     *
     * <p>A pool of 32 is the fixed point because it is an ordinary production choice, comfortably above the
     * common default of 10 and below anything anyone would call generous.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void theWriterCountAgainstAFixedPool() throws Exception {
        int pool = 32;
        int[] counts = {8, 16, 24, 32, 48, 64, 100};
        List<Sized> optimistic = new ArrayList<>();
        List<Sized> locked = new ArrayList<>();
        for (int writers : counts) {
            optimistic.add(runWithPool(pool, 4, Path.OPTIMISTIC, writers));
            locked.add(runWithPool(pool, 4, Path.LOCKED, writers));
        }
        writerTable("optimistic update+commit, pool fixed at " + pool, optimistic);
        writerTable("locked sync, pool fixed at " + pool, locked);

        System.out.printf("%n=== how many writers can a pool of %d carry? ===%n", pool);
        System.out.printf("  %8s  %24s  %24s%n", "writers", "optimistic", "locked");
        for (int i = 0; i < counts.length; i++) {
            Sized o = optimistic.get(i);
            Sized l = locked.get(i);
            System.out.printf("  %8d  %11s %4d/%-4d  %11s %4d/%-4d%n",
                    counts[i], o.completed() ? "completed" : "COLLAPSED", o.landed(), counts[i] * EDITS_PER_WRITER,
                    l.completed() ? "completed" : "COLLAPSED", l.landed(), counts[i] * EDITS_PER_WRITER);
        }

        Sized fewest = optimistic.get(0);
        assertTrue(fewest.completed() && fewest.poolFailures() == 0
                        && fewest.landed() == fewest.writers() * fewest.editsPerWriter(),
                "a pool of " + pool + " could not carry even " + counts[0] + " writers on the optimistic path, "
                        + "which would mean the commit body holds far more connections per writer than the "
                        + "nesting accounts for — read that as a defect in the commit path, not as a sizing result");
        for (Sized l : locked) {
            assertTrue(l.completed() && l.poolFailures() == 0 && l.landed() == l.writers() * l.editsPerWriter(),
                    "the locked path failed to carry " + l.writers() + " writers on a pool of " + pool + ": "
                            + l.landed() + " of " + (l.writers() * EDITS_PER_WRITER) + " edits landed. The lock "
                            + "admits one writer to the critical section at a time, so its connection demand must "
                            + "not scale with the writer count — if it does, the flat-demand finding is wrong");
        }
    }

    /**
     * The third axis: fix the pool and the writers, and vary how many <b>nodes</b> the fleet has.
     *
     * <p>The two previous sweeps held the fleet at four nodes throughout, which quietly assumed node count was not
     * a variable in the connection story. It is worth checking rather than assuming, because every node brings its
     * own {@link JdbcCommitCoordinator} and {@link JdbcPersistenceProvider} — so if connection demand were per
     * node rather than per in-flight writer, a wider fleet would need a bigger pool for the same user count, and
     * the sizing rule from the writer sweep would be wrong in exactly the direction that hurts: a deployment that
     * scaled out would silently need re-tuning.
     *
     * <p>Pool 32 and 24 writers puts both paths comfortably inside their working band at four nodes, so any node
     * effect shows up as a change in throughput or in peak connections rather than as a collapse that would mask
     * it. {@code FleetThroughputBenchmarkTest} already establishes that nodes add no <em>commit</em> capacity on a
     * hot project, because the coordinator serializes them on one latch row; the question here is narrower and
     * different — whether they add connection <em>demand</em>.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void theNodeCountAgainstAFixedPoolAndWriterCount() throws Exception {
        int pool = 32;
        int writers = 24;
        int edits = 20;     // 480 edits a run: enough that wall time is work rather than JIT warm-up
        int repeats = 3;    // and repeated, because one run of anything this short is a coin toss
        int[] nodeCounts = {1, 2, 4, 8, 16};
        List<Sized> optimistic = new ArrayList<>();
        List<Sized> locked = new ArrayList<>();
        List<double[]> optimisticRates = new ArrayList<>();
        List<double[]> lockedRates = new ArrayList<>();
        // One untimed pass so the first measured point is not paying for class loading and JIT that every later
        // point gets for free — without it the 1-node row reads as slow and the 16-node row as fast, which is a
        // warm-up artefact and looks exactly like a scaling trend.
        runWithPool(pool, 4, Path.OPTIMISTIC, writers, edits);
        runWithPool(pool, 4, Path.LOCKED, writers, edits);
        for (int nodes : nodeCounts) {
            optimistic.add(best(pool, nodes, Path.OPTIMISTIC, writers, edits, repeats, optimisticRates));
            locked.add(best(pool, nodes, Path.LOCKED, writers, edits, repeats, lockedRates));
        }
        nodeTable("optimistic update+commit, pool " + pool + ", " + writers + " writers", nodeCounts,
                optimistic, optimisticRates);
        nodeTable("locked sync, pool " + pool + ", " + writers + " writers", nodeCounts, locked, lockedRates);

        for (int i = 0; i < nodeCounts.length; i++) {
            for (Sized r : List.of(optimistic.get(i), locked.get(i))) {
                assertTrue(r.completed() && r.poolFailures() == 0 && r.landed() == r.writers() * r.editsPerWriter(),
                        "a fleet of " + nodeCounts[i] + " nodes could not carry " + writers + " writers on a pool "
                                + "of " + pool + ": " + r.landed() + " of " + (r.writers() * r.editsPerWriter())
                                + " edits landed. Both paths carry this load at four nodes, so a failure here "
                                + "means node count is itself consuming pool capacity — which would make the "
                                + "writer-count sizing rule wrong for any fleet that scales out");
            }
        }
    }

    /**
     * The fourth axis: fix the pool, the writers and the nodes, and vary the size of the model being edited.
     *
     * <p>Every sweep before this one ran against a <b>one-element</b> seed, which made the commit body almost
     * free. That is a convenient way to isolate connection contention and a poor model of a deployment, and it
     * leaves one thing untested that could overturn the sizing rule: a bigger model means a longer commit body,
     * and the commit body runs <em>inside</em> the connection the coordinator is holding. If holding it longer
     * raises the number held at once, the rule "pool ≥ writers" would be necessary but not sufficient, and the
     * collapse threshold would move with model size — which an operator sizing a pool from a user count would
     * never see coming.
     *
     * <p>Fixed at pool 32, 24 writers, 4 nodes — the working band from the previous sweeps — so model size is the
     * only thing changing. Sizes match {@code HundredClientContentionBenchmarkTest} so the fleet's numbers can be
     * read against the in-process ones.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void theModelSizeAgainstAFixedFleet() throws Exception {
        int pool = 32;
        int writers = 24;
        int nodes = 4;
        int edits = 10;
        int repeats = 3;
        int[] sizes = {0, 200, 1_000, 5_000};
        List<Sized> optimistic = new ArrayList<>();
        List<Sized> locked = new ArrayList<>();
        List<double[]> optimisticRates = new ArrayList<>();
        List<double[]> lockedRates = new ArrayList<>();
        runWithPool(pool, nodes, Path.OPTIMISTIC, writers, edits, 200); // untimed warm-up, as in the node sweep
        for (int books : sizes) {
            optimistic.add(bestAtSize(pool, nodes, Path.OPTIMISTIC, writers, edits, books, repeats, optimisticRates));
            locked.add(bestAtSize(pool, nodes, Path.LOCKED, writers, edits, books, repeats, lockedRates));
        }
        sizeTable("optimistic update+commit, pool " + pool + ", " + writers + " writers, " + nodes + " nodes",
                sizes, optimistic, optimisticRates);
        sizeTable("locked sync, pool " + pool + ", " + writers + " writers, " + nodes + " nodes",
                sizes, locked, lockedRates);

        for (int i = 0; i < sizes.length; i++) {
            for (Sized r : List.of(optimistic.get(i), locked.get(i))) {
                assertTrue(r.completed() && r.poolFailures() == 0 && r.landed() == r.writers() * r.editsPerWriter(),
                        "at a model of " + sizes[i] + " elements the fleet could not carry " + writers
                                + " writers on a pool of " + pool + ": " + r.landed() + " of "
                                + (r.writers() * r.editsPerWriter()) + " edits landed. This load is carried at a "
                                + "one-element model, so a failure here means the commit body's cost changes how "
                                + "many connections are held at once — and the pool would have to be sized "
                                + "against the model as well as the writers, which nothing tells an operator");
            }
        }
    }

    /**
     * The fifth axis: how big a <b>change package</b> each commit carries, with everything else fixed.
     *
     * <p>Every sweep above committed exactly one operation at a time, which is the least realistic thing about
     * them. A client that has been offline reconnects with a batch, and the batch is the unit the protocol was
     * designed around — so the operationally interesting question is what a bigger package costs, and whether
     * batching is a way to buy back the throughput that model size takes away.
     *
     * <p>The <b>number of commits is held constant</b> and only the payload varies. That is the choice that makes
     * this measurable: holding total operations constant instead would shrink the commit count as the batch grew,
     * so contention would fall at the same time as payload rose and the two effects would be inseparable. With
     * commits fixed, the contention pattern is identical in every row and the only variable is package size.
     *
     * <p>Reported in both currencies, because they move in opposite directions and only one of them is the user's:
     * <b>commits/s</b> is what the server is asked to do, <b>operations/s</b> is how much work actually lands.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void theChangePackageSizeAgainstAFixedFleet() throws Exception {
        int pool = 32;
        int writers = 24;
        int nodes = 4;
        int commitsPerWriter = 10;
        int books = 200;
        int repeats = 3;
        int[] batches = {1, 5, 20, 100};
        List<Sized> optimistic = new ArrayList<>();
        List<Sized> locked = new ArrayList<>();
        List<double[]> optimisticRates = new ArrayList<>();
        List<double[]> lockedRates = new ArrayList<>();
        runWithPool(pool, nodes, Path.OPTIMISTIC, writers, commitsPerWriter, books, 5); // untimed warm-up
        for (int batch : batches) {
            optimistic.add(bestAtBatch(pool, nodes, Path.OPTIMISTIC, writers, commitsPerWriter, books, batch,
                    repeats, optimisticRates));
            locked.add(bestAtBatch(pool, nodes, Path.LOCKED, writers, commitsPerWriter, books, batch, repeats,
                    lockedRates));
        }
        batchTable("optimistic update+commit, pool " + pool + ", " + writers + " writers, " + nodes + " nodes, "
                + books + " elements", batches, optimistic, optimisticRates);
        batchTable("locked sync, pool " + pool + ", " + writers + " writers, " + nodes + " nodes, " + books
                + " elements", batches, locked, lockedRates);

        for (int i = 0; i < batches.length; i++) {
            for (Sized r : List.of(optimistic.get(i), locked.get(i))) {
                assertTrue(r.completed() && r.poolFailures() == 0
                                && r.landed() == r.writers() * r.editsPerWriter(),
                        "a change package of " + batches[i] + " operation(s) could not be carried: " + r.landed()
                                + " of " + (r.writers() * r.editsPerWriter()) + " commits landed. The commit count "
                                + "is identical in every row of this sweep, so a failure here is the package size "
                                + "itself and not the contention around it");
            }
        }
    }

    /** {@link #bestAtSize} with a batch size; the package is the variable, everything else is held. */
    private Sized bestAtBatch(int pool, int nodes, Path path, int writers, int commits, int books, int batch,
                              int repeats, List<double[]> rates) throws Exception {
        List<Sized> runs = new ArrayList<>();
        double[] observed = new double[repeats];
        for (int i = 0; i < repeats; i++) {
            Sized r = runWithPool(pool, nodes, path, writers, commits, books, batch);
            runs.add(r);
            observed[i] = r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0;
        }
        java.util.Arrays.sort(observed);
        rates.add(observed);
        runs.sort(java.util.Comparator.comparingDouble(
                r -> r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0));
        return runs.get(repeats / 2);
    }

    /** The change-package table, in both currencies: commits the server handles, operations the users land. */
    private void batchTable(String label, int[] batches, List<Sized> results, List<double[]> rates) {
        System.out.printf("%n=== %s (median of 3) ===%n", label);
        System.out.printf("  %8s  %9s  %10s  %17s  %10s  %10s  %s%n",
                "ops/cmt", "commits", "commits/s", "(min-max of 3)", "ops/s", "refusals", "peak used");
        for (int i = 0; i < results.size(); i++) {
            Sized r = results.get(i);
            double[] seen = rates.get(i);
            double commitsPerSec = seen[seen.length / 2];
            System.out.printf("  %8d  %4d/%-4d  %10.0f  %17s  %10.0f  %10d  %d%n",
                    batches[i], r.landed(), r.writers() * r.editsPerWriter(),
                    commitsPerSec, String.format("%.0f - %.0f", seen[0], seen[seen.length - 1]),
                    commitsPerSec * batches[i], r.refused(), r.peakInUse());
        }
    }

    /**
     * <b>Single node on durable, in-process H2</b> — the small-deployment shape, and the one the other sweeps
     * have not touched.
     *
     * <p>Everything above runs on {@code jdbc:h2:mem:}, which never writes to disk. That isolates contention
     * cleanly and models no deployment at all. A single Vellum node over a file-backed H2 in the same JVM is a
     * real and common configuration — one server, embedded database, no network anywhere — and it sits between
     * the two substrates already measured: real durability like PostgreSQL, no client/server hop like the
     * in-memory store.
     *
     * <p>Run with {@code WRITE_DELAY=0}, which is <em>not</em> H2's default and is the difference between a
     * database that keeps acknowledged commits and one that does not. Measured directly by killing a committing
     * JVM with {@code SIGKILL}: at H2's default write delay a run that had acknowledged 3,103,824 commits
     * recovered 3,052,335 of them, losing 51,489 — roughly the last quarter-second of acknowledged work — while
     * the same test at {@code WRITE_DELAY=0} lost none across three runs. The parameter costs about 19x in raw
     * commit rate and is the price of the durability the rest of this product is built around; a client that
     * fsyncs its pending log per record deserves a server that does not throw away the commit it acknowledged.
     *
     * <h2>What it measures out at</h2>
     * Measured with <b>symmetric retry</b> — both paths back off identically after a refusal. That was not always
     * true, and the correction matters enough to state before the numbers: lock refusals used to sleep while
     * stale-base rejections spun, so the optimistic path was retried by an aggressive client and the locked path
     * by a polite one. A sleeping writer releases its pooled connection and a spinning one holds it, which is
     * exactly the variable these tables are about.
     *
     * <pre>
     *   writers   optimistic ops/s   locked ops/s   peak conns
     *         4    55                 47              5
     *         8   126                 62              9
     *        16   130                 72             17
     *        24   247                 66             25
     *        32   COLLAPSED (5/160)   70             32
     * </pre>
     *
     * <p><b>The collapse at writers = pool survives the fix.</b> Under identical retry policy the optimistic path
     * still lands 5 of 160 at 32 writers while the locked path lands 160 of 160, and its {@code commit-rejected}
     * count is zero there — those writers never reach a commit to be rejected, they are stuck waiting for
     * connections. So the graceful-degradation difference between the paths is a property of the system, not of
     * how this harness retried them. That was worth checking rather than assuming, because it is the claim these
     * benchmarks have been repeating.
     *
     * <p><b>The throughput gap between the paths was not.</b> Under the old asymmetric policy optimistic measured
     * up to 1,398 ops/s against locked's 59 at sixteen writers — roughly 18x. Under symmetric retry it is 130
     * against 72, under 2x. Most of the apparent advantage was the optimistic path being allowed to spin.
     * Anywhere earlier work in this class quotes an optimistic-versus-locked throughput ratio from before this
     * change, that ratio is inflated for this reason.
     *
     * <p>Durable in-process H2 still sits between the substrates either side of it — hundreds of ops/s against
     * ~13,000 for in-memory H2 and 14–25 for PostgreSQL over TCP. Most of the gap below in-memory is fsync.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void aSingleNodeOnDurableInProcessH2() throws Exception {
        int pool = 32;
        int[] counts = {4, 8, 16, 24, 32};
        int commits = 5;
        int ops = 20;
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("vellum-durable-h2-");
        try {
            List<Sized> optimistic = new ArrayList<>();
            List<Sized> locked = new ArrayList<>();
            for (int writers : counts) {
                optimistic.add(runWithPool(pool, 1, Path.OPTIMISTIC, writers, commits, 200, ops,
                        durableUrl(dir, "o" + writers)));
                locked.add(runWithPool(pool, 1, Path.LOCKED, writers, commits, 200, ops,
                        durableUrl(dir, "l" + writers)));
            }
            durableTable("optimistic, single node, durable in-process H2, pool " + pool, counts, optimistic, ops);
            durableTable("locked sync, single node, durable in-process H2, pool " + pool, counts, locked, ops);

            for (int i = 0; i < counts.length; i++) {
                // Strictly below the pool, not equal to it. At 32 writers on a pool of 32 the optimistic path
                // lands 5 of 160 here — the same parity failure PostgreSQL shows, and the third substrate to
                // show it. Only in-memory H2 ever completed at writers == pool, which is now clearly the
                // outlier rather than the rule.
                if (counts[i] >= pool) {
                    continue;
                }
                for (Sized r : List.of(optimistic.get(i), locked.get(i))) {
                    assertTrue(r.completed() && r.landed() == r.writers() * r.editsPerWriter(),
                            "a single node on durable H2 landed " + r.landed() + " of "
                                    + (r.writers() * r.editsPerWriter()) + " commits at " + counts[i]
                                    + " writers on a pool of " + pool + ". That is strictly below the pool, so "
                                    + "this is durability cost rather than connection starvation");
                    assertTrue(r.peakInUse() <= r.writers() + 2,
                            "peak connections " + r.peakInUse() + " for " + r.writers() + " writers on durable "
                                    + "H2: the one-connection-per-concurrent-writer rule must not depend on the "
                                    + "datastore, or a deployment cannot size its pool from its user count");
                }
            }
        } finally {
            try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(dir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
                    try {
                        java.nio.file.Files.deleteIfExists(f);
                    } catch (java.io.IOException ignored) {
                        // best effort: a scratch database left behind fails nothing
                    }
                });
            }
        }
    }

    /**
     * A file-backed H2 URL carrying the durability parameter.
     *
     * <p>{@code WRITE_DELAY=0} is spelled here rather than assumed, because H2's default is not it and the
     * difference does not show up in any throughput number — only in what survives a kill.
     */
    private static String durableUrl(java.nio.file.Path dir, String name) {
        return "jdbc:h2:file:" + dir.resolve(name) + ";WRITE_DELAY=0";
    }

    /** The durable single-node table, reported in commits and operations because both are asked about. */
    private void durableTable(String label, int[] counts, List<Sized> results, int ops) {
        System.out.printf("%n=== %s ===%n", label);
        System.out.printf("  %8s  %9s  %10s  %10s  %14s  %14s  %s%n",
                "writers", "commits", "commits/s", "ops/s", "lock-refused", "commit-rejected", "peak used");
        for (int i = 0; i < results.size(); i++) {
            Sized r = results.get(i);
            double rate = r.landed() / Math.max(0.001, r.wallSeconds());
            System.out.printf("  %8d  %4d/%-4d  %10.0f  %10.0f  %14d  %14d  %d%n",
                    counts[i], r.landed(), r.writers() * r.editsPerWriter(), rate, rate * ops,
                    r.lockRefusals(), r.commitRejects(), r.peakInUse());
        }
    }

    /**
     * <b>Four nodes against durable H2 in server mode</b> — the configuration that decomposes the cost of a real
     * datastore into its two parts.
     *
     * <h2>What this isolates</h2>
     * Three substrates are already measured and each differs from its neighbour in two ways at once, so no
     * comparison between them attributes cost to one cause:
     *
     * <ul>
     *   <li><b>In-memory H2, in process</b> — no durability, no hop. ~13,000 ops/s.</li>
     *   <li><b>Durable H2, in process, single node</b> — durability, still no hop. Hundreds of ops/s.</li>
     *   <li><b>PostgreSQL over TCP, four nodes</b> — durability <em>and</em> a hop, and a different engine. 14–25
     *       ops/s.</li>
     * </ul>
     *
     * <p>The gap from the second to the third was attributed to "the client/server hop", which was a guess with a
     * confound in it: PostgreSQL is also not H2. This run holds the engine and the durability setting fixed and
     * adds only the hop — the same H2, the same {@code WRITE_DELAY=0}, the same fleet width as the PostgreSQL run,
     * reached over a TCP socket instead of in-process. Whatever separates it from the in-process durable numbers
     * is the hop; whatever separates it from PostgreSQL is PostgreSQL.
     *
     * <p>Parameters match {@code aSingleNodeOnDurableInProcessH2} exactly (pool 32, 5 commits of 20 operations per
     * writer, 200-element model) so the two tables can be read against each other directly. The only deliberate
     * difference is four nodes instead of one, matching the PostgreSQL runs — and the node sweep already
     * established that fleet width moves neither throughput nor connection demand, so it is not a second variable.
     *
     * <h2>The decomposition, measured at one configuration</h2>
     * All three H2 substrates at <b>16 writers, 4 nodes, pool 32, 5 commits of 20 operations, 200-element model,
     * one JVM, symmetric retry</b> — only the storage differs. Two runs:
     *
     * <pre>
     *   H2 in memory, in process     4,864 – 5,666 ops/s
     *   H2 durable, in process         177 –   199 ops/s     durability costs 27.5x – 28.5x
     *   H2 durable, SERVER mode        140 –   116 ops/s     the socket costs a further 1.3x – 1.7x
     * </pre>
     *
     * <p><b>Durability dominates and the socket is nearly free.</b> Writing to disk costs about 28x; putting a
     * TCP hop in front of the same engine costs under 2x on top of that. A deployment choosing between an
     * embedded database and a server-mode one is choosing between 177 and 140 ops/s here — the decision should be
     * made on operability, not on this.
     *
     * <p><b>Two earlier versions of this table were wrong, in opposite directions.</b> The first attributed the
     * PostgreSQL numbers largely to "not having a client/server hop", overweighting the hop. The second, which
     * corrected that, drew its four rows from <em>different sweeps</em> — 100 operations per commit for the
     * in-memory figure, 20 for the durable ones, 5 for a PostgreSQL writer sweep — so the costs it reported
     * included the parameter changes between them. It put the change of engine at ~20x. On comparable
     * configuration (24 writers, 20 operations per commit, 4 nodes) server-mode H2 runs at 160 ops/s against
     * PostgreSQL's 43–49, which is nearer <b>3–4x</b> than 20x. The engine still costs the most of any single
     * change measured here, but far less than a table built from mismatched runs suggested.
     *
     * <p>The PostgreSQL comparison keeps its earlier caveat: both engines are set to their durable mode, but the
     * two guarantees were not shown to be equal — H2 at {@code WRITE_DELAY=0} was verified only against
     * {@code SIGKILL}, which is process-crash durability, while PostgreSQL's {@code synchronous_commit} fsyncs
     * WAL, a stronger promise about power loss that nothing here exercises. Some of the remaining difference may
     * be PostgreSQL keeping a promise H2 is not making.
     *
     * <p>Two structural results repeat on this substrate: peak connections is one per writer over a socket
     * exactly as in process, and {@code commit-rejected} is zero on the locked path at every writer count.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void aFourNodeFleetOnDurableH2InServerMode() throws Exception {
        int pool = 32;
        int[] counts = {4, 8, 16, 24, 32};
        int commits = 5;
        int ops = 20;
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("vellum-h2-server-");
        org.h2.tools.Server tcp = org.h2.tools.Server.createTcpServer(
                "-tcpPort", "0", "-baseDir", dir.toString(), "-ifNotExists").start();
        try {
            int port = tcp.getPort();
            List<Sized> optimistic = new ArrayList<>();
            List<Sized> locked = new ArrayList<>();
            for (int writers : counts) {
                optimistic.add(runWithPool(pool, 4, Path.OPTIMISTIC, writers, commits, 200, ops,
                        serverUrl(port, "o" + writers)));
                locked.add(runWithPool(pool, 4, Path.LOCKED, writers, commits, 200, ops,
                        serverUrl(port, "l" + writers)));
            }
            durableTable("optimistic, 4 nodes, durable H2 in SERVER mode, pool " + pool, counts, optimistic, ops);
            durableTable("locked sync, 4 nodes, durable H2 in SERVER mode, pool " + pool, counts, locked, ops);

            // The decomposition, at ONE fixed configuration across all three H2 substrates. The earlier version
            // of this table drew its rows from different sweeps — 100 operations per commit for the in-memory
            // figure, 20 for the durable ones, 5 for a PostgreSQL writer sweep — so the "costs" it reported
            // included the parameter changes between them. Same writers, same nodes, same pool, same payload,
            // same model, same JVM, same retry policy; only the storage changes.
            int at = 16;
            java.nio.file.Path memDir = java.nio.file.Files.createTempDirectory("vellum-h2-decomp-");
            try {
                Sized memory = runWithPool(pool, 4, Path.OPTIMISTIC, at, commits, 200, ops, null);
                Sized inProcess = runWithPool(pool, 4, Path.OPTIMISTIC, at, commits, 200, ops,
                        "jdbc:h2:file:" + memDir.resolve("d") + ";WRITE_DELAY=0");
                Sized server = runWithPool(pool, 4, Path.OPTIMISTIC, at, commits, 200, ops, serverUrl(port, "dcmp"));
                System.out.printf("%n=== what durability and a socket each cost, %d writers, 4 nodes, pool %d, "
                        + "%d ops/commit ===%n", at, pool, ops);
                double[] rates = new double[3];
                Sized[] all = {memory, inProcess, server};
                String[] names = {"H2 in memory, in process   ", "H2 durable, in process     ",
                        "H2 durable, SERVER mode    "};
                for (int k = 0; k < 3; k++) {
                    rates[k] = all[k].landed() * (double) ops / Math.max(0.001, all[k].wallSeconds());
                    System.out.printf("  %s %10.0f ops/s%n", names[k], rates[k]);
                }
                System.out.printf("  durability costs %.1fx; the client/server socket costs a further %.1fx%n",
                        rates[0] / Math.max(0.001, rates[1]), rates[1] / Math.max(0.001, rates[2]));
            } finally {
                try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(memDir)) {
                    paths.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
                        try {
                            java.nio.file.Files.deleteIfExists(f);
                        } catch (java.io.IOException ignored) {
                            // best effort
                        }
                    });
                }
            }

            for (int i = 0; i < counts.length; i++) {
                if (counts[i] >= pool) {
                    continue; // parity has no margin on any durable substrate; established twice already
                }
                for (Sized r : List.of(optimistic.get(i), locked.get(i))) {
                    assertTrue(r.completed() && r.landed() == r.writers() * r.editsPerWriter(),
                            "a 4-node fleet on server-mode H2 landed " + r.landed() + " of "
                                    + (r.writers() * r.editsPerWriter()) + " commits at " + counts[i]
                                    + " writers, strictly below the pool of " + pool);
                    assertTrue(r.peakInUse() <= r.writers() + 2,
                            "peak connections " + r.peakInUse() + " for " + r.writers() + " writers over a TCP "
                                    + "socket. One connection per concurrent writer has held on every substrate "
                                    + "measured; a hop must not change it, or the sizing rule depends on how the "
                                    + "database is reached and not just on how many people are writing");
                }
            }
        } finally {
            tcp.stop();
            try (java.util.stream.Stream<java.nio.file.Path> paths = java.nio.file.Files.walk(dir)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(f -> {
                    try {
                        java.nio.file.Files.deleteIfExists(f);
                    } catch (java.io.IOException ignored) {
                        // best effort: a scratch database left behind fails nothing
                    }
                });
            }
        }
    }

    /** A server-mode H2 URL carrying the same durability parameter the in-process durable run uses. */
    private static String serverUrl(int port, String name) {
        return "jdbc:h2:tcp://localhost:" + port + "/" + name + ";WRITE_DELAY=0";
    }

    /** {@link #best} with a model size; kept separate so the node sweep's signature stays about node count. */
    private Sized bestAtSize(int pool, int nodes, Path path, int writers, int edits, int books, int repeats,
                             List<double[]> rates) throws Exception {
        List<Sized> runs = new ArrayList<>();
        double[] observed = new double[repeats];
        for (int i = 0; i < repeats; i++) {
            Sized r = runWithPool(pool, nodes, path, writers, edits, books);
            runs.add(r);
            observed[i] = r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0;
        }
        java.util.Arrays.sort(observed);
        rates.add(observed);
        runs.sort(java.util.Comparator.comparingDouble(
                r -> r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0));
        return runs.get(repeats / 2);
    }

    /** The model-size table. Peak connections is again the column that decides whether the sizing rule holds. */
    private void sizeTable(String label, int[] sizes, List<Sized> results, List<double[]> rates) {
        System.out.printf("%n=== %s (median of 3) ===%n", label);
        System.out.printf("  %9s  %9s  %9s  %10s  %17s  %10s  %s%n",
                "elements", "completed", "landed", "edits/s", "(min-max of 3)", "refusals", "peak used");
        for (int i = 0; i < results.size(); i++) {
            Sized r = results.get(i);
            double[] seen = rates.get(i);
            System.out.printf("  %9s  %9s  %4d/%-4d  %10.0f  %17s  %10d  %d%n",
                    sizes[i] == 0 ? "1" : String.format("%,d", sizes[i]), r.completed() ? "yes" : "NO",
                    r.landed(), r.writers() * r.editsPerWriter(),
                    seen[seen.length / 2],
                    String.format("%.0f - %.0f", seen[0], seen[seen.length - 1]),
                    r.refused(), r.peakInUse());
        }
    }

    /**
     * Runs one point {@code repeats} times, records every rate, and returns the median run.
     *
     * <p>The first version of this sweep reported a single run per point and produced 102, 634, 422, 718 and
     * 1,482 edits/s across the five node counts — a fourteenfold swing that reads as a dramatic scaling trend and
     * is nothing but variance on a workload too small to measure. Reporting a median with its spread is what makes
     * the difference between a trend and noise visible in the output rather than only to whoever ran it twice.
     */
    private Sized best(int pool, int nodes, Path path, int writers, int edits, int repeats, List<double[]> rates)
            throws Exception {
        List<Sized> runs = new ArrayList<>();
        double[] observed = new double[repeats];
        for (int i = 0; i < repeats; i++) {
            Sized r = runWithPool(pool, nodes, path, writers, edits);
            runs.add(r);
            observed[i] = r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0;
        }
        java.util.Arrays.sort(observed);
        rates.add(observed);
        runs.sort(java.util.Comparator.comparingDouble(
                r -> r.completed() ? r.landed() / Math.max(0.001, r.wallSeconds()) : 0));
        return runs.get(repeats / 2);
    }

    /** The node sweep's table. Peak connections is the column that answers the question; rates carry their spread. */
    private void nodeTable(String label, int[] nodeCounts, List<Sized> results, List<double[]> rates) {
        System.out.printf("%n=== %s (median of 3) ===%n", label);
        System.out.printf("  %6s  %9s  %9s  %10s  %17s  %10s  %s%n",
                "nodes", "completed", "landed", "edits/s", "(min-max of 3)", "refusals", "peak used");
        for (int i = 0; i < results.size(); i++) {
            Sized r = results.get(i);
            double[] seen = rates.get(i);
            System.out.printf("  %6d  %9s  %4d/%-4d  %10.0f  %17s  %10d  %d%n",
                    nodeCounts[i], r.completed() ? "yes" : "NO",
                    r.landed(), r.writers() * r.editsPerWriter(),
                    seen[seen.length / 2],
                    String.format("%.0f - %.0f", seen[0], seen[seen.length - 1]),
                    r.refused(), r.peakInUse());
        }
    }

    /** The writer sweep's table: same columns, keyed by writers rather than pool. */
    private void writerTable(String label, List<Sized> results) {
        System.out.printf("%n=== %s ===%n", label);
        System.out.printf("  %8s  %9s  %9s  %9s  %10s  %9s  %8s  %9s  %s%n",
                "writers", "completed", "landed", "edits/s", "refusals", "pool-fail", "waits", "timeouts",
                "peak used");
        for (Sized r : results) {
            System.out.printf("  %8d  %9s  %4d/%-4d  %9s  %10d  %9d  %8d  %9d  %d%n",
                    r.writers(), r.completed() ? "yes" : "NO",
                    r.landed(), r.writers() * r.editsPerWriter(),
                    r.completed() ? String.format("%.0f", r.landed() / Math.max(0.001, r.wallSeconds())) : "-",
                    r.refused(), r.poolFailures(), r.waits(), r.timeouts(), r.peakInUse());
        }
    }

    /** One sweep's table. Both paths print identically so the two can be read against each other directly. */
    private void table(String label, List<Sized> results) {
        System.out.printf("%n=== %s: fleet of 4 nodes, %d writers, one project ===%n", label, WRITERS);
        System.out.printf("  %5s  %9s  %9s  %9s  %10s  %9s  %8s  %9s  %9s  %s%n",
                "pool", "completed", "landed", "edits/s", "refusals", "pool-fail", "waits", "timeouts",
                "max wait", "peak used");
        for (Sized r : results) {
            System.out.printf("  %5d  %9s  %4d/%-4d  %9s  %10d  %9d  %8d  %9d  %7.0f ms  %d%n",
                    r.poolSize(), r.completed() ? "yes" : "NO",
                    r.landed(), r.writers() * r.editsPerWriter(),
                    r.completed() ? String.format("%.0f", r.landed() / Math.max(0.001, r.wallSeconds())) : "-",
                    r.refused(), r.poolFailures(),
                    r.waits(), r.timeouts(), r.maxWaitMillis(), r.peakInUse());
        }
    }

    /**
     * A single point: does a fleet on a pool of {@code poolSize} get 100 writers through, and at what cost?
     *
     * <p>Every failure mode is caught and counted rather than thrown, because the interesting output of a run that
     * cannot complete is <em>how</em> it failed to — a report saying "0 landed, 300 borrow timeouts" is the
     * finding, and an exception escaping to the runner would replace it with a stack trace.
     */
    private Sized runWithPool(int poolSize, int nodes, Path path) throws Exception {
        return runWithPool(poolSize, nodes, path, WRITERS);
    }

    private Sized runWithPool(int poolSize, int nodes, Path path, int writers) throws Exception {
        return runWithPool(poolSize, nodes, path, writers, EDITS_PER_WRITER);
    }

    private Sized runWithPool(int poolSize, int nodes, Path path, int writers, int editsPerWriter)
            throws Exception {
        return runWithPool(poolSize, nodes, path, writers, editsPerWriter, 0);
    }

    private Sized runWithPool(int poolSize, int nodes, Path path, int writers, int editsPerWriter, int books)
            throws Exception {
        return runWithPool(poolSize, nodes, path, writers, editsPerWriter, books, 1);
    }

    private Sized runWithPool(int poolSize, int nodes, Path path, int writers, int editsPerWriter, int books,
                              int opsPerCommit) throws Exception {
        return runWithPool(poolSize, nodes, path, writers, editsPerWriter, books, opsPerCommit, null);
    }

    /** {@code url} names a datastore explicitly; null keeps the in-memory H2 every other sweep here uses. */
    private Sized runWithPool(int poolSize, int nodes, Path path, int writers, int editsPerWriter, int books,
                              int opsPerCommit, String url) throws Exception {
        JdbcDataSource raw = new JdbcDataSource();
        raw.setURL(url == null
                ? "jdbc:h2:mem:pool" + poolSize + "_" + System.nanoTime() + ";DB_CLOSE_DELAY=-1"
                : url);
        BoundedPool pool = new BoundedPool(raw, poolSize, BORROW_TIMEOUT_MILLIS);

        List<RepositoryService> fleet = new ArrayList<>(nodes);
        for (int i = 0; i < nodes; i++) {
            // The lock store must be the shared JDBC one, or "locked" would mean a per-node lock and the fleet
            // would not be serialized at all — four writers inside the section instead of one, measured as if it
            // were the locked path. It also borrows connections, which is part of what is being counted.
            fleet.add(new RepositoryService(new JdbcPersistenceProvider(pool))
                    .withCommitCoordinator(new JdbcCommitCoordinator(pool))
                    .withLockManager(new LockManager(new JdbcLockStore(pool))));
        }
        // books == 0 keeps the one-element seed the pool and writer sweeps used, so their numbers stay
        // comparable; anything larger seeds a real model, which is what makes the commit body — and therefore
        // the time a connection is held inside the critical section — cost something.
        com.humanfactor.emf.repository.model.Project seed;
        if (books == 0) {
            InMemoryProject tiny = new InMemoryProject();
            tiny.addElement(ModelElement.create(BOOK, "Book"));
            seed = tiny;
        } else {
            seed = com.humanfactor.emf.repository.it.client.GutenbergFixture.small(books).baseProject().copy();
            seed.addElement(ModelElement.create(BOOK, "Book")); // the element every writer edits, at any size
        }
        fleet.get(0).share(P, seed, log("seed"));

        LongAdder landed = new LongAdder();
        LongAdder lockRefusals = new LongAdder();
        LongAdder commitRejects = new LongAdder();
        LongAdder poolFailures = new LongAdder();
        LongAdder gaveUp = new LongAdder();
        AtomicInteger stillRunning = new AtomicInteger(writers);
        CountDownLatch ready = new CountDownLatch(writers);
        CountDownLatch go = new CountDownLatch(1);

        ExecutorService threads = Executors.newFixedThreadPool(writers);
        boolean completed;
        double wallSeconds;
        try {
            List<Future<?>> futures = new ArrayList<>(writers);
            for (int w = 0; w < writers; w++) {
                int writer = w;
                RepositoryService node = fleet.get(w % nodes);
                futures.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        writeEdits(node, writer, path, editsPerWriter, opsPerCommit, landed, lockRefusals,
                                commitRejects, poolFailures, gaveUp);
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
        return new Sized(poolSize, writers, editsPerWriter, completed, (int) landed.sum(),
                (int) lockRefusals.sum(), (int) commitRejects.sum(), (int) poolFailures.sum(), wallSeconds,
                pool.waits(), pool.timeouts(), pool.maxWaitMillis(), pool.peakInUse());
    }

    /**
     * One writer's edits through the optimistic path, retrying a stale base against a moving head.
     *
     * <p>Optimistic rather than locked because the subject is the <em>commit latch</em> and the connections it
     * holds, and the sync lock would serialize writers before they ever reached it — hiding the very contention
     * being measured behind a different queue.
     */
    private void writeEdits(RepositoryService node, int writer, Path path, int editsPerWriter,
                            int opsPerCommit, LongAdder landed, LongAdder lockRefusals,
                            LongAdder commitRejects, LongAdder poolFailures, LongAdder gaveUp) {
        for (int edit = 0; edit < editsPerWriter; edit++) {
            long backoff = 1;
            long giveUpAt = System.currentTimeMillis() + WRITER_DEADLINE_MILLIS;
            boolean landedThis = false;
            while (System.currentTimeMillis() < giveUpAt) {
                LockToken held = null;
                try {
                    if (path == Path.LOCKED) {
                        // What sync() does server-side: take the project, read head under it, commit, release.
                        // Not the full client sync — there is no ProjectSpace or merge here — but it is the same
                        // resource shape, which is what the pool question turns on, and holding everything else
                        // identical is what makes the two tables comparable.
                        held = node.acquireLock(P, "w" + writer);
                    }
                    VersionId head = node.headOf(P, Branch.DEFAULT);
                    // One commit carrying opsPerCommit operations: distinct features so nothing collapses under
                    // canonization and the package is genuinely the size it claims to be.
                    List<AbstractOperation> ops = new ArrayList<>(opsPerCommit);
                    for (int op = 0; op < opsPerCommit; op++) {
                        ops.add(new AttributeOperation(BOOK, "f" + writer + "-" + edit + "-" + op, null, "v"));
                    }
                    ChangePackage cp = new ChangePackage(ops, log("w" + writer));
                    node.commit(P, Branch.DEFAULT, head, cp, log("w" + writer), "w" + writer, null);
                    landed.increment();
                    landedThis = true;
                    break;
                } catch (LockUnavailableException busy) {
                    lockRefusals.increment();
                    try {
                        Thread.sleep(backoff + java.util.concurrent.ThreadLocalRandom.current().nextLong(backoff + 1));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    backoff = Math.min(50, backoff * 2);
                } catch (CommitRejectedException staleOrLocked) {
                    commitRejects.increment(); // head moved first, or the project is locked by another writer
                    // The SAME backoff a lock refusal gets. Until this line the two paths were retried under
                    // different policies — lock refusals slept, stale-base rejections spun — which confounded
                    // every locked-vs-optimistic comparison in this class: a sleeping writer releases its pooled
                    // connection and a spinning one holds it, so "the locked path degrades gracefully" was partly
                    // a statement about the harness. Symmetric retry is the only way the two columns compare.
                    try {
                        Thread.sleep(backoff + java.util.concurrent.ThreadLocalRandom.current().nextLong(backoff + 1));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    backoff = Math.min(50, backoff * 2);
                } catch (RuntimeException e) {
                    // A pool exhaustion surfaces here, wrapped by whichever layer borrowed the connection.
                    if (mentionsPool(e)) {
                        poolFailures.increment();
                        return; // this writer is done; the run will report the fleet could not carry the load
                    }
                    throw e;
                } finally {
                    if (held != null) {
                        node.releaseLock(P, held);
                    }
                }
            }
            if (!landedThis) {
                gaveUp.increment(); // ran out of wall clock, which is a liveness failure and must not read as fine
                return;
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
