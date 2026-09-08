package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.it.server.DyingDataSource;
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
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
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
                    i -> mortalNode(fleet, i));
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
                    i -> mortalNode(fleet, i));
        }
    }

    /**
     * The {@link Backend} for actor {@code i}: its pinned fleet node, and the ability to kill and restart it.
     *
     * <p>Every call resolves {@code fleet.node(i)} <b>afresh</b> rather than capturing the service once, which is
     * the entire reason this is not {@link Backend#forService}. A restart replaces the node in its slot, and an
     * actor holding a reference to the dead one would keep talking to a corpse — a fault no operator can produce,
     * since a client reconnects to whatever is now answering at that address. Resolving late is what makes the
     * restart mean "the machine came back" instead of "the machine came back and nobody noticed".
     */
    private static Backend mortalNode(Fleet fleet, int i) {
        return new Backend() {
            @Override public CheckoutResult checkout(String projectId) {
                return fleet.node(i).checkout(projectId);
            }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return fleet.node(i).checkoutVersion(projectId, version);
            }
            @Override public RepositoryEndpoint endpoint() {
                return liveEndpoint(fleet, i);
            }
            @Override public boolean canKillNode() {
                return true;
            }
            @Override public void armNodeDeath(int statements) {
                fleet.source(i).arm(statements);
            }
            @Override public void restartNode() {
                fleet.restart(i);
            }
            @Override public boolean nodeDied() {
                return fleet.source(i).died();
            }
        };
    }

    /**
     * A {@link RepositoryEndpoint} that resolves node {@code i} on <b>every call</b>, so a restart is picked up.
     *
     * <h2>Why this is not just returning the node</h2>
     * {@code SynchronizationController} takes its endpoint once, in its constructor, and holds it for the life of
     * the actor. Handing it the live {@link RepositoryService} means handing it <em>that</em> service — so when
     * the node is replaced, the actor goes on calling the dead one and every later request fails, which is not a
     * node death, it is a client that never reconnects. No operator can produce that: a client talks to an address
     * and something is answering there or nothing is.
     *
     * <p>A {@link Proxy} rather than a hand-written forwarder because the endpoint's surface is wide and growing,
     * and a forwarder that missed a method would silently keep one call pinned to the dead node — the exact bug
     * this exists to avoid, hidden in the fix for it.
     */
    private static RepositoryEndpoint liveEndpoint(Fleet fleet, int i) {
        return (RepositoryEndpoint) Proxy.newProxyInstance(
                JdbcTortureRunner.class.getClassLoader(), new Class<?>[] {RepositoryEndpoint.class},
                (proxy, method, args) -> {
                    try {
                        return method.invoke(fleet.node(i), args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause(); // the service's own exception, not a reflection wrapper around it
                    }
                });
    }

    /**
     * A fleet of {@link RepositoryService} nodes sharing one H2 datastore and JDBC coordination stores — the same
     * shape {@code ConcurrencyInvariantTest.Cluster.of(JDBC)} builds. Closing it shuts the in-memory database down so a
     * soak of many runs does not accumulate {@code DB_CLOSE_DELAY=-1} databases.
     */
    private static final class Fleet implements AutoCloseable {
        private final JdbcDataSource dataSource;
        private final List<RepositoryService> nodes;
        /**
         * Each node's own database access, wrapped so it can be killed.
         *
         * <p>Per node rather than one shared wrapper, because the whole question a fleet answers is what the
         * <em>other</em> machines do while one is down. A single wrapper would take the fleet down together, which
         * is a power cut in the datacentre and a different (much less interesting) fault. Disarmed unless a
         * scenario asks for node deaths, and a disarmed wrapper forwards every call unchanged — so a run without
         * the axis behaves exactly as it did before it existed.
         */
        private final List<DyingDataSource> sources;

        /** An immortal node used only for reading and seeding; see {@link #oracle()}. */
        private final RepositoryService oracle;

        private Fleet(JdbcDataSource dataSource, List<RepositoryService> nodes, List<DyingDataSource> sources,
                      RepositoryService oracle) {
            this.dataSource = dataSource;
            this.nodes = nodes;
            this.sources = sources;
            this.oracle = oracle;
        }

        static Fleet open() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:torture-" + DB_SEQ.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
            List<RepositoryService> ns = new ArrayList<>(FLEET);
            List<DyingDataSource> ss = new ArrayList<>(FLEET);
            for (int i = 0; i < FLEET; i++) {
                DyingDataSource source = new DyingDataSource(ds);
                ss.add(source);
                ns.add(start(source));
            }
            return new Fleet(ds, ns, ss, new RepositoryService(new JdbcPersistenceProvider(ds))
                    .withCommitCoordinator(new JdbcCommitCoordinator(ds))
                    .withCommitTokenStore(new JdbcCommitTokenStore(ds))
                    .withLockManager(new LockManager(new JdbcLockStore(ds))));
        }

        /** One node: everything it touches goes through {@code source}, so killing the source kills the node. */
        private static RepositoryService start(DyingDataSource source) {
            return new RepositoryService(new JdbcPersistenceProvider(source))
                    .withCommitCoordinator(new JdbcCommitCoordinator(source))
                    .withCommitTokenStore(new JdbcCommitTokenStore(source))
                    .withLockManager(new LockManager(new JdbcLockStore(source)));
        }

        RepositoryService node(int i) {
            return nodes.get(i % nodes.size());
        }

        DyingDataSource source(int i) {
            return sources.get(i % sources.size());
        }

        /**
         * Replaces node {@code i} with a freshly started one on the same shared database.
         *
         * <p>Both the service and its data source are new: a dead source stays dead by design, so reusing it would
         * make the restart a no-op that looks like a recovery. The new node inherits nothing but the database,
         * which is the whole claim a fleet makes about where its state lives.
         */
        void restart(int i) {
            int slot = i % nodes.size();
            DyingDataSource fresh = new DyingDataSource(dataSource);
            sources.set(slot, fresh);
            nodes.set(slot, start(fresh));
        }

        /**
         * The read side for the oracle and the seed share.
         *
         * <p>Straight off the shared datastore rather than through any fleet member, because the oracle has to be
         * able to read after a node death and node 0 is a node like any other — killable, and killed by any
         * scenario whose actor 0 draws the fault. A judge that can be taken down by the thing it is judging is not
         * a judge.
         */
        RepositoryService oracle() {
            return oracle;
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
