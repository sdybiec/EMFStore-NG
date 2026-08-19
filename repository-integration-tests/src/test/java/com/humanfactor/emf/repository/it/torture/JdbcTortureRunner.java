package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.commit.JdbcCommitTokenStore;
import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The <b>JDBC fleet</b> substrate runner (design note §"Option 1 — the substrate", Tier&nbsp;D): the <em>same</em>
 * full-catalog {@link ClientActor}s and the <em>same</em> scenario, but now spread across a <b>fleet of separate
 * {@link RepositoryService} nodes over one shared H2 datastore</b>, coordinated by {@link JdbcCommitCoordinator} /
 * {@link JdbcCommitTokenStore} / {@link JdbcLockStore}. Each actor is pinned to its own node, so every commit an actor
 * makes goes through a <em>different</em> JVM's engine and the nodes agree only through the database — the real
 * distributed tier, where cross-node commit ordering, lock contention, and exactly-once are actually exercised (a
 * per-JVM lock cannot cover this; that is why the finding-#5 in-process {@code ReadWriteLock} is not the whole story).
 *
 * <p>This deliberately reuses the exact fleet wiring {@code ConcurrencyInvariantTest} pins ("extend that, don't
 * reinvent it") and the same {@link Backend} seam Tier&nbsp;C uses — so the only thing that changes versus Tier&nbsp;A is
 * <em>which node</em> each actor's checkout/commit/update lands on. The {@link ConvergenceOracle} reads node&nbsp;0 (any
 * node sees the same shared store), so convergence is asserted against the true fleet-wide head.
 *
 * <p>Two entry points, matching the two schedulers the harness already has:
 * <ul>
 *   <li>{@link #runScheduled} — the deterministic single-threaded {@link LogicalScheduler} plan across the fleet:
 *       commits are serial, but each still crosses node boundaries and the JDBC coordinator, so a fleet must still
 *       converge to one head (fast enough for an always-on case).</li>
 *   <li>{@link #runContended} — the real-thread {@link BarrierRunner} across the fleet: concurrent commits from
 *       different nodes genuinely race the cross-node coordinator and lock store (the headline Tier-D capability; a
 *       gated soak, since it is the slowest tier).</li>
 * </ul>
 */
final class JdbcTortureRunner {

    /** Nodes in the fleet; actor {@code i} is pinned to node {@code i % FLEET}. */
    static final int FLEET = 4;

    private static final AtomicInteger DB_SEQ = new AtomicInteger();

    private JdbcTortureRunner() {
    }

    /** Deterministic logical-scheduler run across the JDBC fleet. */
    static TortureHarness.Result runScheduled(ScenarioSpec spec) throws Exception {
        Path durabilityRoot = spec.crashProbability() > 0
                ? Files.createTempDirectory("vellum-torture-jdbc-") : null;
        try (Fleet fleet = Fleet.open()) {
            TortureHarness.Bootstrap boot = TortureHarness.bootstrap(spec, durabilityRoot, fleet.oracle(),
                    p -> fleet.oracle().share(TortureHarness.PROJECT_ID, p, TortureHarness.SEED_LOG).id(),
                    i -> Backend.forService(fleet.node(i)));
            return TortureHarness.runScheduled(spec, boot);
        } finally {
            deleteRecursively(durabilityRoot);
        }
    }

    /** Real-thread contention run across the JDBC fleet — concurrent cross-node commits race the coordinator. */
    static TortureHarness.Result runContended(ScenarioSpec spec) throws Exception {
        try (Fleet fleet = Fleet.open()) {
            return BarrierRunner.run(spec, fleet.oracle(),
                    p -> fleet.oracle().share(TortureHarness.PROJECT_ID, p, TortureHarness.SEED_LOG).id(),
                    i -> Backend.forService(fleet.node(i)));
        }
    }

    /**
     * A fleet of {@link RepositoryService} nodes sharing one H2 datastore and JDBC coordination stores — the same
     * shape {@code ConcurrencyInvariantTest.Cluster.of(JDBC)} builds. Closing it shuts the in-memory database down so a
     * soak of many runs does not accumulate {@code DB_CLOSE_DELAY=-1} databases.
     */
    private static final class Fleet implements AutoCloseable {
        private final JdbcDataSource dataSource;
        private final List<RepositoryService> nodes;

        private Fleet(JdbcDataSource dataSource, List<RepositoryService> nodes) {
            this.dataSource = dataSource;
            this.nodes = nodes;
        }

        static Fleet open() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:torture-" + DB_SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
            List<RepositoryService> ns = new ArrayList<>(FLEET);
            for (int i = 0; i < FLEET; i++) {
                ns.add(new RepositoryService(new JdbcPersistenceProvider(ds))
                        .withCommitCoordinator(new JdbcCommitCoordinator(ds))
                        .withCommitTokenStore(new JdbcCommitTokenStore(ds))
                        .withLockManager(new LockManager(new JdbcLockStore(ds))));
            }
            return new Fleet(ds, ns);
        }

        RepositoryService node(int i) {
            return nodes.get(i % nodes.size());
        }

        /** The read side for the oracle and the seed share — any node sees the same shared store. */
        RepositoryService oracle() {
            return nodes.get(0);
        }

        @Override
        public void close() {
            // Drop the in-memory database (DB_CLOSE_DELAY=-1 keeps it alive otherwise) so soaks don't leak databases.
            try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
                s.execute("SHUTDOWN");
            } catch (SQLException ignored) {
                // best-effort teardown — a failed shutdown must not mask the run's outcome
            }
        }
    }

    /** Best-effort recursive delete of a scenario's durability scratch tree (deepest paths first). */
    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
