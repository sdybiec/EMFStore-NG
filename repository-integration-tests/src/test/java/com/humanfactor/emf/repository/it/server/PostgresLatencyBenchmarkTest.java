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
    private static final long WRITER_DEADLINE_MILLIS = 120_000;
    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private record Row(long delayMicros, boolean completed, int landed, int refused, double wallSeconds,
                       long roundTrips, int peakInUse, long poolWaits) {}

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
                assertTrue(r.completed() && r.landed() == WRITERS * COMMITS_PER_WRITER,
                        "at a one-way delay of " + (r.delayMicros() / 1000.0) + " ms the fleet landed "
                                + r.landed() + " of " + (WRITERS * COMMITS_PER_WRITER) + " commits on PostgreSQL. "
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
     * Peak connections must stay within a writer per writer, whatever the path and however far away the database.
     *
     * <p>The slack is two, not zero, and it is not a fudge to make a number fit: connections are held briefly by
     * things that are not writer threads — the seed share, and the pool's own release window as a borrower hands
     * a permit back. Asserting exact equality would fail on scheduling noise and teach the next reader to widen
     * it until it means nothing. Two is small enough that a per-node or per-round-trip leak still fails here.
     */
    private void assertBounded(Row r, String path) {
        assertTrue(r.peakInUse() <= WRITERS + 2,
                "on the " + path + " path at a one-way delay of " + (r.delayMicros() / 1000.0) + " ms the fleet "
                        + "held " + r.peakInUse() + " connections at once for " + WRITERS + " writers. The sizing "
                        + "rule this whole series rests on is that connection demand tracks the concurrent writer "
                        + "count and nothing else; demand above that means something holds a connection per node, "
                        + "per round trip or per retry, and a pool sized from a user count would be short");
    }

    private Row run(long delayMicros, boolean locked) throws Exception {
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
        LongAdder refused = new LongAdder();
        CountDownLatch ready = new CountDownLatch(WRITERS);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(WRITERS);
        boolean completed = true;
        double wall;
        try {
            List<Future<?>> futures = new ArrayList<>(WRITERS);
            for (int w = 0; w < WRITERS; w++) {
                int writer = w;
                RepositoryService node = fleet.get(w % NODES);
                futures.add(threads.submit(() -> {
                    ready.countDown();
                    go.await();
                    write(node, writer, locked, landed, refused);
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
        return new Row(delayMicros, completed, (int) landed.sum(), (int) refused.sum(), wall,
                latent.roundTrips(), pool.peakInUse(), pool.waits());
    }

    private void write(RepositoryService node, int writer, boolean locked, LongAdder landed, LongAdder refused) {
        for (int commit = 0; commit < COMMITS_PER_WRITER; commit++) {
            long backoff = 1;
            long giveUpAt = System.currentTimeMillis() + WRITER_DEADLINE_MILLIS;
            while (System.currentTimeMillis() < giveUpAt) {
                LockToken held = null;
                try {
                    if (locked) {
                        held = node.acquireLock(P, "w" + writer);
                    }
                    VersionId head = node.headOf(P, Branch.DEFAULT);
                    List<AbstractOperation> ops = new ArrayList<>(OPS_PER_COMMIT);
                    for (int op = 0; op < OPS_PER_COMMIT; op++) {
                        ops.add(new AttributeOperation(BOOK, "f" + writer + "-" + commit + "-" + op, null, "v"));
                    }
                    node.commit(P, Branch.DEFAULT, head, new ChangePackage(ops, log("w" + writer)),
                            log("w" + writer), "w" + writer, null);
                    landed.increment();
                    break;
                } catch (LockUnavailableException busy) {
                    refused.increment();
                    try {
                        Thread.sleep(backoff + java.util.concurrent.ThreadLocalRandom.current().nextLong(backoff + 1));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    backoff = Math.min(50, backoff * 2);
                } catch (CommitRejectedException stale) {
                    refused.increment();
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
        System.out.printf("  %10s  %9s  %9s  %10s  %10s  %12s  %10s  %s%n",
                "one-way", "completed", "commits", "commits/s", "ops/s", "round trips", "refusals", "peak used");
        for (Row r : rows) {
            System.out.printf("  %8.1f ms  %9s  %4d/%-4d  %10.1f  %10.0f  %12d  %10d  %d%n",
                    r.delayMicros() / 1000.0, r.completed() ? "yes" : "NO",
                    r.landed(), WRITERS * COMMITS_PER_WRITER,
                    r.landed() / Math.max(0.001, r.wallSeconds()),
                    r.landed() * (double) OPS_PER_COMMIT / Math.max(0.001, r.wallSeconds()),
                    r.roundTrips(), r.refused(), r.peakInUse());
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
