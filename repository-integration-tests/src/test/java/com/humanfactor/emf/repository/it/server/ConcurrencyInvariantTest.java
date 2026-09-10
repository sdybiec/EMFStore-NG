package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.commit.JdbcCommitTokenStore;
import com.humanfactor.emf.repository.server.lock.JdbcLockStore;
import com.humanfactor.emf.repository.server.lock.LockManager;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.LockUnavailableException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.RepositoryService;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A concurrency-invariant harness (spec §7, §14.3, §14.8): unlike the throughput benchmarks, this asserts
 * <em>correctness invariants</em> under many-thread, many-round adversarial interleaving — a lost update,
 * a double-commit, or a double-granted lease is a hard failure, not a slow number. Each server-side
 * invariant runs on <b>both</b> coordination backends, since fleet-wide coordination is where races bite:
 *
 * <ul>
 *   <li>{@link Backend#IN_MEMORY} — one {@link RepositoryService} (its {@code LocalCommitCoordinator} /
 *       in-memory lock + token stores) hit by many client threads: the single-node critical section.</li>
 *   <li>{@link Backend#JDBC} — a fleet of separate services over one shared H2 datastore, coordinated by
 *       {@link JdbcCommitCoordinator} / {@link JdbcLockStore} / {@link JdbcCommitTokenStore}: the real
 *       multi-node case a per-JVM map cannot cover.</li>
 * </ul>
 *
 * <p>Runs in the normal suite at modest scale; {@code -Dvellum.stress=true} cranks threads/rounds up for a
 * soak. The client durable-log isolation invariant is backend-independent and runs once.
 */
class ConcurrencyInvariantTest {

    enum Backend { IN_MEMORY, JDBC }

    private static final boolean STRESS = Boolean.getBoolean("vellum.stress");
    private static final int THREADS = STRESS ? 16 : 6;
    private static final int ROUNDS = STRESS ? 60 : 15;
    private static final int FLEET = 4; // JDBC nodes; ignored for in-memory (always one server)

    private static int dbSeq = 0; // guarded by construction order; each test method gets a fresh cluster

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    // ---- INV-1: no lost update under concurrent commits ------------------------

    @ParameterizedTest
    @EnumSource(Backend.class)
    void concurrentCommitsNeverLoseAnUpdate(Backend backend) throws Exception {
        String proj = "inv1-" + backend;
        try (Cluster cluster = Cluster.of(backend)) {
            ExecutorService pool = Executors.newFixedThreadPool(THREADS);
            try {
            VersionId head = cluster.any().share(proj, bookProject(), log).id();
            // RETRY-POLICY: not a retry loop. Each round fires THREADS commits at one base and asks how many were
            // granted; a refusal is the recorded outcome, not something to try again. Retrying would destroy the
            // invariant being measured — the losers are the evidence.
            for (int r = 0; r < ROUNDS; r++) {
                VersionId base = head;
                CyclicBarrier barrier = new CyclicBarrier(THREADS);
                List<Future<String>> fs = new ArrayList<>();
                for (int t = 0; t < THREADS; t++) {
                    int id = t;
                    fs.add(pool.submit(() -> {
                        barrier.await(); // line every thread up on the same base
                        try {
                            cluster.node(id).commit(proj, Branch.DEFAULT, base, setTitle("r" + id), log, "o" + id);
                            return "OK";
                        } catch (CommitRejectedException rejected) {
                            return "REJECTED";
                        }
                    }));
                }
                long wins = 0;
                for (Future<String> f : fs) {
                    if (f.get().equals("OK")) {
                        wins++;
                    }
                }
                assertEquals(1, wins, "exactly one commit may win each round (round " + r + ")");
                head = cluster.any().headOf(proj, Branch.DEFAULT);
            }
            // The history advanced by exactly one version per round, with a contiguous, well-formed chain.
            List<Version> history = cluster.any().getHistory(proj, Branch.DEFAULT);
            assertEquals(1 + ROUNDS, history.size(), "one winner per round, no lost or phantom versions");
            assertContiguous(history);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ---- INV-2: exactly-once under concurrent same-token retries ---------------

    @ParameterizedTest
    @EnumSource(Backend.class)
    void concurrentSameTokenCommitsAreExactlyOnce(Backend backend) throws Exception {
        String proj = "inv2-" + backend;
        int tokens = STRESS ? 30 : 10;
        try (Cluster cluster = Cluster.of(backend)) {
            ExecutorService pool = Executors.newFixedThreadPool(THREADS);
            try {
            cluster.any().share(proj, bookProject(), log);
            // RETRY-POLICY: not a retry loop. One idempotency token per iteration, raced by THREADS commits that
            // must all dedupe to the same version. Nothing here is re-attempted after a refusal.
            for (int k = 0; k < tokens; k++) {
                int round = k;
                VersionId base = cluster.any().headOf(proj, Branch.DEFAULT);
                CommitToken token = CommitToken.create();
                CyclicBarrier barrier = new CyclicBarrier(THREADS);
                List<Future<VersionId>> fs = new ArrayList<>();
                for (int t = 0; t < THREADS; t++) {
                    int id = t;
                    fs.add(pool.submit(() -> {
                        barrier.await(); // same token, same base, fired together — a retry racing its original
                        return cluster.node(id).commit(proj, Branch.DEFAULT, base, setTitle("v" + round), log, "o", token).id();
                    }));
                }
                VersionId winner = fs.get(0).get();
                for (Future<VersionId> f : fs) {
                    assertEquals(winner, f.get(), "every racer must dedupe to the identical version (token " + k + ")");
                }
            }
            // One append per token — no duplicates from the concurrent retries.
            assertEquals(1 + tokens, cluster.any().getHistory(proj, Branch.DEFAULT).size(),
                    "exactly one version appended per token");
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ---- INV-3: a sync lease is never granted to two owners at once ------------

    @ParameterizedTest
    @EnumSource(Backend.class)
    void concurrentLockAcquiresGrantExactlyOneHolder(Backend backend) throws Exception {
        String proj = "inv3-" + backend;
        try (Cluster cluster = Cluster.of(backend)) {
            ExecutorService pool = Executors.newFixedThreadPool(THREADS);
            try {
            cluster.any().share(proj, bookProject(), log);
            for (int r = 0; r < ROUNDS; r++) {
                CyclicBarrier barrier = new CyclicBarrier(THREADS);
                List<Future<LockToken>> fs = new ArrayList<>();
                for (int t = 0; t < THREADS; t++) {
                    int id = t;
                    fs.add(pool.submit(() -> {
                        barrier.await(); // every owner contends for the free lease at once
                        try {
                            return cluster.node(id).acquireLock(proj, "owner" + id);
                        } catch (LockUnavailableException unavailable) {
                            return null; // lost the race — a live lease is held by someone else
                        }
                    }));
                }
                LockToken held = null;
                int granted = 0;
                for (Future<LockToken> f : fs) {
                    LockToken token = f.get();
                    if (token != null) {
                        granted++;
                        held = token;
                    }
                }
                assertEquals(1, granted, "at most one live lease may exist at any instant (round " + r + ")");
                cluster.node(0).releaseLock(proj, held); // release so the next round starts free
            }
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ---- INV-4: independent durable workspaces never cross-contaminate ---------

    @Test
    void independentDurableWorkspacesRecoverExactlyTheirOwnPending(@TempDir Path work) throws Exception {
        int workspaces = THREADS;
        int opsEach = STRESS ? 500 : 120;
        ExecutorService pool = Executors.newFixedThreadPool(workspaces);
        try {
            CyclicBarrier barrier = new CyclicBarrier(workspaces);
            List<Future<Boolean>> fs = new ArrayList<>();
            for (int w = 0; w < workspaces; w++) {
                int id = w;
                fs.add(pool.submit(() -> {
                    Path dir = work.resolve("ws" + id);
                    Project working = bookProject();
                    ProjectSpace ps = new ProjectSpace("p" + id, working, VersionId.of("base"));
                    ps.enableDurability(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
                    ApiChangeRecorder recorder = new ApiChangeRecorder();
                    recorder.install(ps);
                    barrier.await(); // all workspaces write their durable logs concurrently
                    for (int i = 0; i < opsEach; i++) {
                        recorder.setAttribute(book, "f" + id + "-" + i, "v" + i); // distinct features → no collapse
                    }
                    ps.flush();
                    // Reopen from disk and assert this workspace recovered exactly its own ops, in order.
                    // try/finally rather than a trailing close(): every path out of this block is an early
                    // return, so a close at the end would run only on success — the case that needs it least.
                    ProjectSpace recovered = ProjectSpace.recover(dir, bookProject());
                    try {
                        if (recovered.pendingOperations().size() != opsEach) {
                            return false;
                        }
                        for (int i = 0; i < opsEach; i++) {
                            AttributeOperation op = (AttributeOperation) recovered.pendingOperations().get(i);
                            if (!op.featureName().equals("f" + id + "-" + i)) {
                                return false; // an op from another workspace, or out of order → cross-contamination
                            }
                        }
                        return true;
                    } finally {
                        recovered.close();
                        ps.close();
                    }
                }));
            }
            for (Future<Boolean> f : fs) {
                assertTrue(f.get(), "each workspace must recover exactly its own pending log, uncorrupted");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- cluster + fixtures ----------------------------------------------------

    /** A set of {@link RepositoryService} nodes over one coordination domain — one server, or a JDBC fleet. */
    private static final class Cluster implements AutoCloseable {
        private final List<RepositoryService> nodes;

        private Cluster(List<RepositoryService> nodes) {
            this.nodes = nodes;
        }

        static Cluster of(Backend backend) {
            if (backend == Backend.IN_MEMORY) {
                // One node, many client threads: the in-JVM critical section (LocalCommitCoordinator + in-memory
                // lock/token stores) is the thing under test.
                return new Cluster(List.of(new RepositoryService(new InMemoryPersistenceProvider())));
            }
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:conc-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
            List<RepositoryService> ns = new ArrayList<>();
            for (int i = 0; i < FLEET; i++) {
                ns.add(new RepositoryService(new JdbcPersistenceProvider(ds))
                        .withCommitCoordinator(new JdbcCommitCoordinator(ds))
                        .withCommitTokenStore(new JdbcCommitTokenStore(ds))
                        .withLockManager(new LockManager(new JdbcLockStore(ds))));
            }
            return new Cluster(ns);
        }

        RepositoryService node(int i) {
            return nodes.get(i % nodes.size());
        }

        RepositoryService any() {
            return nodes.get(0);
        }

        @Override
        public void close() {
            // H2 in-memory DB is released when the last connection drops (DB_CLOSE_DELAY governs); nothing to do.
        }
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage setTitle(String value) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, value)), log);
    }

    /** Asserts an oldest-first history is a well-formed chain: v0 has no parent, each next links to the prior. */
    private static void assertContiguous(List<Version> history) {
        assertNull(history.get(0).previous(), "the root version has no parent");
        for (int i = 1; i < history.size(); i++) {
            assertNotNull(history.get(i).previous(), "non-root version must link to a parent");
            assertEquals(history.get(i - 1).id(), history.get(i).previous(),
                    "each version must chain to its immediate predecessor (index " + i + ")");
            assertTrue(history.get(i).sequence() > history.get(i - 1).sequence(), "sequence must strictly increase");
        }
    }
}
