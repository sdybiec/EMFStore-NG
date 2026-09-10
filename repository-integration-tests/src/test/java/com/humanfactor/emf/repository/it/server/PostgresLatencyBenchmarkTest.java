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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import javax.sql.DataSource;
import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fleet against a <b>real</b> datastore, with network distance as a swept axis.
 *
 * <h2>Why this is the measurement the other sweeps were missing</h2>
 * Every number in {@code FleetConnectionPoolBenchmarkTest} came from H2 in memory, which answers in microseconds
 * and never fsyncs. Its headline result — that peak connection demand is flat against pool size, fleet width,
 * model size and package size, and tracks only the concurrent writer count — was measured under the one condition
 * most likely to hide a counterexample. A commit body that returns instantly holds its connection for no time at
 * all, so overlap between writers is minimal by construction. Push the database further away and the body holds
 * its connection across every round trip, which is the plausible way the flat result could have been an artefact.
 *
 * <p>So this runs the same fleet against PostgreSQL over TCP, with a swept one-way delay on every statement, and
 * asks whether the sizing rule survives contact with a real network.
 *
 * <h2>Getting it to run at all</h2>
 * Finding out required fixing the product first: seven of Vellum's twenty-nine tables could not be created on
 * PostgreSQL, because {@code versions} and {@code commit_tokens} used {@code BLOB} and two audit tables used
 * {@code AUTO_INCREMENT}, neither of which PostgreSQL has. That is guarded now by
 * {@code SchemaDialectPortabilityTest}, and it is worth stating plainly that the fault was invisible from inside
 * a build whose every test uses H2.
 *
 * <h2>The writer sweep: the sizing rule needs margin here, and the paths diverge</h2>
 * The same question the H2 sweeps answered exactly — how many writers does a pool of 32 carry — asked of a real
 * datastore, at zero injected delay:
 *
 * <pre>
 *   writers   optimistic              locked                  peak conns (both)
 *         8   completed  24/24        completed   24/24        9
 *        16   completed  48/48        completed   48/48       17
 *        24   completed  72/72        completed   72/72       25
 *        32   SHORT      93/96        completed   96/96       32
 *        48   SHORT      93/144       completed  144/144      32
 *        64   SHORT      93/192       SHORT      163/192      32
 * </pre>
 *
 * <p><b>"Pool ≥ writers" was exact on H2 and needs margin here.</b> At 32 writers on a pool of 32 the optimistic
 * path lands 93 of 96 — it fails <em>at</em> parity, where H2 completed and only failed past it. Peak usage
 * explains it: a writer briefly holds a second connection while its first is still open, so a pool sized at
 * exactly the writer count has no room for the overlap. Size above the writer count, not at it.
 *
 * <p>Past parity the optimistic path does not degrade, it <b>plateaus</b>: 93 commits landed at 32 writers, 93 at
 * 48, 93 at 64. Adding writers past the pool adds nothing at all — the same absolute amount of work completes and
 * everything beyond it is refusals.
 *
 * <p>And the two paths <b>diverge</b>, which contradicts what was predicted before this ran. Having established
 * that both need a connection per contending writer, the expectation was that both would hit the same wall at 32.
 * They do not: the locked path completes 144 of 144 at <b>48 writers on a pool of 32</b> and only falls short at
 * 64. Peak connections is 32 for both, so the difference is not demand but behaviour under refusal — a writer
 * refused the lock sleeps, releasing its connection, while an optimistic writer refused for a stale base retries
 * immediately and holds one. Backoff lowers average occupancy even when peak is pinned at the ceiling.
 *
 * <p>So the locked path keeps a graceful-degradation advantage on a real datastore, just not the one earlier
 * commits claimed. It is not that its demand is bounded — that was the H2 artefact — it is that being refused
 * makes a client wait rather than spin. The cost is visible in the refusal column: 17,120 refusals to land 144
 * commits at 48 writers.
 *
 * <h2>What a refusal is, on each path — they are not the same thing</h2>
 * The refusal figures reported here were one column until it was split, and the two paths were never counting
 * the same event. Measured, with the counters separated:
 *
 * <pre>
 *   writers   optimistic: lock-refused / commit-rejected   locked: lock-refused / commit-rejected
 *         8   0 / 80                                          297 / 0
 *        16   0 / 357                                       1,234 / 0
 *        24   0 / 817                                       3,158 / 0
 *        32   0 / 1,344                                     6,790 / 0
 *        48   0 / 1,356                                    17,259 / 0
 *        64   0 / 1,388                                    35,011 / 0
 * </pre>
 *
 * <p>On the <b>locked</b> path every refusal is {@link LockUnavailableException}: another writer holds the
 * project's sync lock. {@code LockManager.acquire} never blocks — {@code tryAcquire} returns null and the manager
 * throws at once — so a contender is refused immediately and backs off. On the <b>optimistic</b> path there are
 * no lock refusals at all, because it takes no lock, and every refusal is a stale base.
 *
 * <p><b>{@code CommitRejectedException} is zero on the locked path at every writer count</b>, and that zero is
 * the load-bearing number rather than a null result. It is direct evidence the lock delivers what it exists for:
 * while a writer holds it, head cannot move underneath, so the base read under the lock is still head at commit.
 * A nonzero value here would mean one of three things, all worth investigating — a lease that expired mid-sync
 * (the 30-second lease has no renewal, pinned by
 * {@code HundredClientContentionBenchmarkTest#aSyncThatOutlivesItsLeaseIsRefusedRatherThanLettingTwoWritersIn}),
 * a client committing without taking the lock while another holds it, or a genuinely stale base, which under a
 * held lock can only arise if some client bypassed the lock entirely. The lock is cooperative, not enforced on
 * the commit path.
 *
 * <p>Reporting the two as one column made the paths look comparable when they are not: 17,259 against 1,356 at
 * 48 writers reads as "the lock is twelve times more contended" and actually contrasts contention-to-acquire with
 * lost optimistic races. Both tables now print them separately.
 *
 * <h2>The latency numbers, under symmetric retry</h2>
 * <pre>
 *   one-way   optimistic ops/s   locked ops/s   peak conns (both)
 *    0.0 ms   48                 62             25
 *    0.5 ms   48                 57             25
 *    2.0 ms   45                 47             25
 *   10.0 ms   27                 31             25
 * </pre>
 *
 * <p>Re-measured after the retry policy was made symmetric, and <b>the figures did not move</b> — 48/62 against
 * the 49/59 recorded before it. That is not a null result but a useful one, because on durable in-process H2 the
 * same change cut optimistic throughput by a factor of ten. The difference is the ratio between what a retry
 * costs and what a commit costs: here a commit takes hundreds of milliseconds, so adding 1–50&nbsp;ms of backoff
 * to a retry is lost in the noise, while on in-process H2 a commit took a few milliseconds and the backoff
 * dominated. A harness artefact is only visible where its magnitude is comparable to the thing measured, which
 * is worth remembering before concluding that a policy change "did nothing".
 *
 * <p>Note also that <b>the locked path is faster here at every distance</b> (62 against 48 at zero delay), the
 * reverse of durable in-process H2 where optimistic led. The two paths trade places by substrate, so neither is
 * simply "the fast one".
 *
 * <h2>Both paths are retried under the same policy, and that had to be checked</h2>
 * A refusal is retried, never abandoned on the first one: each commit gets a wall-clock deadline and, inside it,
 * exponential backoff from 1&nbsp;ms to a 50&nbsp;ms cap with jitter. Abandonment happens only when the deadline
 * expires, and is counted separately so it cannot read as success.
 *
 * <p>That policy is now identical on both paths. It was not: lock refusals slept and stale-base rejections spun,
 * so the optimistic path was being retried by an aggressive client and the locked path by a polite one. Since a
 * sleeping writer releases its pooled connection and a spinning one holds it, the difference sat directly on top
 * of the variable these benchmarks measure — and "the locked path degrades gracefully" was partly a statement
 * about the harness.
 *
 * <p><b>Re-measured under symmetric retry, the structural result is unchanged.</b> The optimistic path still
 * falls short from 32 writers (93/96, 93/144, 93/192) and the locked path still completes through 48 before
 * falling short at 64 (166/192), with peak connections identical. So the divergence between the paths is a
 * property of the system, and the harness was not manufacturing it. Worth confirming rather than assuming: it is
 * the claim these benchmarks have repeated most often.
 *
 * <h2>Skipping honestly</h2>
 * Enabled only when {@code vellum.pg.url} names a server, so the default build skips rather than failing for a
 * missing database — but the skip is <em>visible</em>: the property is named in {@code verification-map.md} with
 * the command that supplies it. A test that quietly passes when its subject is absent is worse than no test, and
 * this benchmark exists because exactly that had happened to Postgres support at large.
 */
class PostgresLatencyBenchmarkTest {

    private static final String P = "shared";
    private static final int WRITERS = 24;
    private static final int COMMITS_PER_WRITER = 5;
    private static final int POOL = 32;
    private static final int NODES = 4;
    private static final int OPS_PER_COMMIT = 20;
    private static final long BORROW_TIMEOUT_MILLIS = 30_000;
    /**
     * How long one commit may keep retrying before its writer gives up.
     *
     * <p>180 s, matching {@code FleetConnectionPoolBenchmarkTest}, and for the reason recorded there: on a slow
     * substrate under contention a single edit legitimately waits tens of seconds for its turn, and a deadline
     * near that waiting time reports the harness rather than the system. This sweep is the slowest thing here —
     * a real datastore with 10 ms injected on every round trip — so it needs the most headroom, not the least.
     */
    private static final long WRITER_DEADLINE_MILLIS = 180_000;

    /**
     * The writers' retry policy — the SDK's {@code SyncRetry}, on the same bounds these sweeps were measured under.
     *
     * <p>1&nbsp;ms floor to a 50&nbsp;ms ceiling. On this substrate that cost is genuinely negligible and the
     * class javadoc says why: a commit here takes hundreds of milliseconds, so tens of milliseconds of backoff
     * disappears into the noise, where on in-process H2 the same backoff was a large fraction of the commit.
     */
    private static final SyncRetry WRITER_RETRY = SyncRetry.defaults()
            .withDeadline(Duration.ofMillis(WRITER_DEADLINE_MILLIS))
            .withBackoff(Duration.ofMillis(1), Duration.ofMillis(50));

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    /**
     * @param lockRefusals  {@code LockUnavailableException} — another writer holds the sync lock. Acquisition
     *                      never blocks, so a contender is refused at once and backs off.
     * @param commitRejects {@code CommitRejectedException} — the commit itself was refused, for a stale base or
     *                      a project locked by someone else. Split from the above because the two mean opposite
     *                      things on the locked path: a lock refusal is the mechanism working, while a commit
     *                      rejection under a held lock would mean head moved while this writer owned the project.
     */
    private record Row(long delayMicros, int writers, int commitsPerWriter, int opsPerCommit,
                       boolean completed, int landed, int lockRefusals, int commitRejects, double wallSeconds,
                       long roundTrips, int peakInUse, long poolWaits) {

        int refused() {
            return lockRefusals + commitRejects;
        }
    }

    /**
     * The sweep: the same fleet at four network distances, on both write paths.
     *
     * <p>Delays are chosen as orders of magnitude rather than as measurements of any particular network — 0 is
     * the loopback the server actually sits on, 0.5 ms is a plausible same-rack round trip, 2 ms a same-datacentre
     * one, and 10 ms a database somebody moved to another region without re-reading this benchmark.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.pg.url", matches = ".+")
    void theFleetAgainstPostgresAcrossNetworkDistance() throws Exception {
        long[] delays = {0, 500, 2_000, 10_000};
        List<Row> optimistic = new ArrayList<>();
        List<Row> locked = new ArrayList<>();
        for (long delay : delays) {
            optimistic.add(run(delay, false));
            locked.add(run(delay, true));
        }
        table("optimistic update+commit on PostgreSQL", optimistic);
        table("locked sync on PostgreSQL", locked);

        System.out.printf("%n=== does network distance break the sizing rule? ===%n");
        System.out.printf("  %10s  %28s  %28s%n", "one-way", "optimistic peak conns", "locked peak conns");
        for (int i = 0; i < delays.length; i++) {
            System.out.printf("  %8.1f ms  %28d  %28d%n",
                    delays[i] / 1000.0, optimistic.get(i).peakInUse(), locked.get(i).peakInUse());
        }

        for (int i = 0; i < delays.length; i++) {
            for (Row r : List.of(optimistic.get(i), locked.get(i))) {
                assertTrue(r.completed() && r.landed() == r.writers() * r.commitsPerWriter(),
                        "at a one-way delay of " + (r.delayMicros() / 1000.0) + " ms the fleet landed "
                                + r.landed() + " of " + (r.writers() * r.commitsPerWriter()) + " commits on PostgreSQL. "
                                + "The same load completes on H2, so a failure here is what the real datastore or "
                                + "the network adds — which is the whole reason this benchmark exists");
            }
        }
        // The rule that survived contact with a real datastore, asserted on BOTH paths rather than only the
        // optimistic one. The H2 sweeps found locked demand flat at 5-7 connections regardless of writers, and
        // concluded the lock converts demand into a constant. It does not: JdbcLockStore.tryAcquire is itself a
        // transaction, so every writer contending for the lock holds a pool connection while doing so, even
        // though only one wins. On H2 that window was too small to see. Here it is the whole picture.
        for (Row r : optimistic) {
            assertBounded(r, "optimistic");
        }
        for (Row r : locked) {
            assertBounded(r, "locked");
        }
    }

    /**
     * The writer sweep against a real datastore: does the "pool ≥ writers, and no margin" cliff hold on Postgres?
     *
     * <p>On H2 it was exact — a pool of 32 carried 32 writers and collapsed at 48 — but that was measured where
     * only the optimistic path needed a connection per writer. On PostgreSQL both paths do, because contending
     * for the lock is itself a transaction, so the interesting question is whether the locked path now hits the
     * same wall and in the same place.
     *
     * <p>Runs at zero injected delay: network distance is already characterized by the sweep above, and adding it
     * here would only slow every point without changing which of them collapse. Payload is small and commits per
     * writer few, because a real datastore fsyncs and this sweep needs six writer counts on both paths.
     */
    @Test
    @EnabledIfSystemProperty(named = "vellum.pg.url", matches = ".+")
    void theWriterCountAgainstPostgresOnAFixedPool() throws Exception {
        int[] counts = {8, 16, 24, 32, 48, 64};
        int commits = 3;
        int ops = 5;
        List<Row> optimistic = new ArrayList<>();
        List<Row> locked = new ArrayList<>();
        for (int writers : counts) {
            optimistic.add(run(0, false, writers, commits, ops));
            locked.add(run(0, true, writers, commits, ops));
        }
        writerTable("optimistic update+commit on PostgreSQL, pool " + POOL, optimistic);
        writerTable("locked sync on PostgreSQL, pool " + POOL, locked);

        System.out.printf("%n=== how many writers does a PostgreSQL pool of %d carry? ===%n", POOL);
        System.out.printf("  %8s  %26s  %26s%n", "writers", "optimistic", "locked");
        for (int i = 0; i < counts.length; i++) {
            Row o = optimistic.get(i);
            Row l = locked.get(i);
            System.out.printf("  %8d  %11s %4d/%-4d peak %-3d  %11s %4d/%-4d peak %-3d%n",
                    counts[i], verdict(o), o.landed(), counts[i] * commits, o.peakInUse(),
                    verdict(l), l.landed(), counts[i] * commits, l.peakInUse());
        }

        // Asserted only where the pool is not the binding constraint, and that boundary is STRICT — writers
        // strictly below the pool size, not equal to it. Measured: at 32 writers on a pool of 32 the optimistic
        // path lands 93 of 96. "Pool >= writers" was exact on H2 and needs margin on a real datastore, because
        // a writer briefly holds a second connection while its held one is still open. Asserting the H2 boundary
        // here would encode a rule the measurement disproves.
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] >= POOL) {
                continue;
            }
            for (Row r : List.of(optimistic.get(i), locked.get(i))) {
                assertTrue(r.completed() && r.landed() == r.writers() * r.commitsPerWriter(),
                        "a PostgreSQL pool of " + POOL + " could not carry " + counts[i] + " writers, which is "
                                + "within it: " + r.landed() + " of " + (counts[i] * commits) + " commits landed. "
                                + "The sizing rule says a connection per concurrent writer suffices, so a failure "
                                + "below the pool size means something holds more than one and the rule is wrong");
                assertBounded(r, counts[i] + " writers");
            }
        }
    }

    private static String verdict(Row r) {
        return r.completed() && r.landed() == r.writers() * r.commitsPerWriter() ? "completed" : "SHORT";
    }

    /** The writer sweep's table, keyed by writer count. */
    private void writerTable(String label, List<Row> rows) {
        System.out.printf("%n=== %s ===%n", label);
        System.out.printf("  %8s  %9s  %9s  %10s  %10s  %13s  %15s  %s%n",
                "writers", "completed", "commits", "commits/s", "ops/s", "lock-refused", "commit-rejected",
                "peak used");
        for (Row r : rows) {
            System.out.printf("  %8d  %9s  %4d/%-4d  %10.1f  %10.0f  %13d  %15d  %d%n",
                    r.writers(), verdict(r), r.landed(), r.writers() * r.commitsPerWriter(),
                    r.landed() / Math.max(0.001, r.wallSeconds()),
                    r.landed() * (double) r.opsPerCommit() / Math.max(0.001, r.wallSeconds()),
                    r.lockRefusals(), r.commitRejects(), r.peakInUse());
        }
    }

    /**
     * Peak connections must stay within a writer per writer, whatever the path and however far away the database.
     *
     * <p>The slack is two, not zero, and it is not a fudge to make a number fit: connections are held briefly by
     * things that are not writer threads — the seed share, and the pool's own release window as a borrower hands
     * a permit back. Asserting exact equality would fail on scheduling noise and teach the next reader to widen
     * it until it means nothing. Two is small enough that a per-node or per-round-trip leak still fails here.
     */
    private void assertBounded(Row r, String path) {
        assertTrue(r.peakInUse() <= r.writers() + 2,
                "on the " + path + " path at a one-way delay of " + (r.delayMicros() / 1000.0) + " ms the fleet "
                        + "held " + r.peakInUse() + " connections at once for " + r.writers() + " writers. The sizing "
                        + "rule this whole series rests on is that connection demand tracks the concurrent writer "
                        + "count and nothing else; demand above that means something holds a connection per node, "
                        + "per round trip or per retry, and a pool sized from a user count would be short");
    }

    private Row run(long delayMicros, boolean locked) throws Exception {
        return run(delayMicros, locked, WRITERS, COMMITS_PER_WRITER, OPS_PER_COMMIT);
    }

    private Row run(long delayMicros, boolean locked, int writers, int commitsPerWriter, int opsPerCommit)
            throws Exception {
        String url = System.getProperty("vellum.pg.url");
        String user = System.getProperty("vellum.pg.user", "vellum");
        String password = System.getProperty("vellum.pg.password", "vellum");
        DriverDataSource raw = new DriverDataSource(url, user, password);
        wipe(raw);
        LatentDataSource latent = new LatentDataSource(raw, delayMicros);
        BoundedPool pool = new BoundedPool(latent, POOL, BORROW_TIMEOUT_MILLIS);

        List<RepositoryService> fleet = new ArrayList<>(NODES);
        for (int i = 0; i < NODES; i++) {
            fleet.add(new RepositoryService(new JdbcPersistenceProvider(pool))
                    .withCommitCoordinator(new JdbcCommitCoordinator(pool))
                    .withLockManager(new LockManager(new JdbcLockStore(pool))));
        }
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(BOOK, "Book"));
        fleet.get(0).share(P, seed, log("seed"));

        LongAdder landed = new LongAdder();
        LongAdder lockRefusals = new LongAdder();
        LongAdder commitRejects = new LongAdder();
        CountDownLatch ready = new CountDownLatch(writers);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(writers);
        boolean completed = true;
        double wall;
        try {
            List<Future<?>> futures = new ArrayList<>(writers);
            for (int w = 0; w < writers; w++) {
                int writer = w;
                RepositoryService node = fleet.get(w % NODES);
                futures.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    write(node, writer, locked, commitsPerWriter, opsPerCommit, landed, lockRefusals,
                            commitRejects);
                    return null;
                }));
            }
            ready.await(60, TimeUnit.SECONDS);
            long t0 = System.nanoTime();
            go.countDown();
            for (Future<?> f : futures) {
                try {
                    f.get(5, TimeUnit.MINUTES);
                } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
                    completed = false;
                }
            }
            wall = (System.nanoTime() - t0) / 1e9;
        } finally {
            threads.shutdownNow();
        }
        return new Row(delayMicros, writers, commitsPerWriter, opsPerCommit, completed, (int) landed.sum(),
                (int) lockRefusals.sum(), (int) commitRejects.sum(), wall, latent.roundTrips(), pool.peakInUse(),
                pool.waits());
    }

    private void write(RepositoryService node, int writer, boolean locked, int commitsPerWriter,
                       int opsPerCommit, LongAdder landed, LongAdder lockRefusals, LongAdder commitRejects) {
        for (int commit = 0; commit < commitsPerWriter; commit++) {
            SyncRetry.Budget budget = WRITER_RETRY.begin();
            while (budget.mayAttempt()) {
                budget.attempted();
                LockToken held = null;
                try {
                    if (locked) {
                        held = node.acquireLock(P, "w" + writer);
                    }
                    VersionId head = node.headOf(P, Branch.DEFAULT);
                    List<AbstractOperation> ops = new ArrayList<>(opsPerCommit);
                    for (int op = 0; op < opsPerCommit; op++) {
                        ops.add(new AttributeOperation(BOOK, "f" + writer + "-" + commit + "-" + op, null, "v"));
                    }
                    node.commit(P, Branch.DEFAULT, head, new ChangePackage(ops, log("w" + writer)),
                            log("w" + writer), "w" + writer, null);
                    landed.increment();
                    break;
                } catch (LockUnavailableException busy) {
                    lockRefusals.increment();
                    if (!budget.pause()) {
                        return;
                    }
                } catch (CommitRejectedException stale) {
                    commitRejects.increment();
                    // The same Budget the lock-refusal branch above uses, for the reason
                    // FleetConnectionPoolBenchmarkTest records: retrying one path with a sleep and the other with
                    // a spin makes the two columns incomparable, because a sleeping writer releases its pooled
                    // connection and a spinning one holds it. Sharing the object rather than duplicating the
                    // schedule is what keeps that true without anyone having to notice.
                    if (!budget.pause()) {
                        return;
                    }
                } finally {
                    if (held != null) {
                        node.releaseLock(P, held);
                    }
                }
            }
        }
    }

    private void table(String label, List<Row> rows) {
        System.out.printf("%n=== %s: %d writers, %d nodes, pool %d, %d ops/commit ===%n",
                label, WRITERS, NODES, POOL, OPS_PER_COMMIT);
        System.out.printf("  %10s  %9s  %9s  %10s  %10s  %12s  %13s  %15s  %s%n",
                "one-way", "completed", "commits", "commits/s", "ops/s", "round trips", "lock-refused",
                "commit-rejected", "peak used");
        for (Row r : rows) {
            System.out.printf("  %8.1f ms  %9s  %4d/%-4d  %10.1f  %10.0f  %12d  %13d  %15d  %d%n",
                    r.delayMicros() / 1000.0, r.completed() ? "yes" : "NO",
                    r.landed(), r.writers() * r.commitsPerWriter(),
                    r.landed() / Math.max(0.001, r.wallSeconds()),
                    r.landed() * (double) r.opsPerCommit() / Math.max(0.001, r.wallSeconds()),
                    r.roundTrips(), r.lockRefusals(), r.commitRejects(), r.peakInUse());
        }
    }

    /** Drops and recreates the public schema so each point starts from an empty, identically-shaped database. */
    private void wipe(DataSource ds) throws SQLException {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA public CASCADE");
            s.execute("CREATE SCHEMA public");
        }
    }

    private LogMessage log(String who) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000), who + " edit");
    }

    /**
     * A {@link DataSource} over {@link DriverManager}, so this class needs no compile-time dependency on any
     * particular JDBC driver — the driver arrives on the test classpath through the {@code postgres-it} profile
     * and the URL names it. That keeps the default build compiling without a PostgreSQL jar it does not use.
     */
    private static final class DriverDataSource implements DataSource {
        private final String url;
        private final String user;
        private final String password;

        DriverDataSource(String url, String user, String password) {
            this.url = url;
            this.user = user;
            this.password = password;
        }

        @Override public Connection getConnection() throws SQLException {
            return DriverManager.getConnection(url, user, password);
        }
        @Override public Connection getConnection(String u, String p) throws SQLException {
            return DriverManager.getConnection(url, u, p);
        }
        @Override public PrintWriter getLogWriter() { return null; }
        @Override public void setLogWriter(PrintWriter out) { }
        @Override public void setLoginTimeout(int seconds) { }
        @Override public int getLoginTimeout() { return 0; }
        @Override public java.util.logging.Logger getParentLogger() { return java.util.logging.Logger.getGlobal(); }
        @Override public <T> T unwrap(Class<T> iface) { throw new UnsupportedOperationException(); }
        @Override public boolean isWrapperFor(Class<?> iface) { return false; }
    }
}
