package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.CommitRejectedException;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's horizontal-scale story (spec §12, §7.1, §14.8): the Gutenberg library lives in a
 * <b>shared JDBC datastore</b>, and two {@link RepositoryService}s stand in for two server nodes behind a
 * load balancer — separate {@link JdbcPersistenceProvider}s over one database, sharing one
 * {@link JdbcCommitCoordinator}. Because the state is in the database, not a node's memory, any node serves
 * any request: work committed on one node is immediately visible from the other, and clients keep
 * collaborating no matter which node they hit.
 *
 * <p>The shared coordinator makes the commit critical section a single fleet-wide section (a database row
 * lock), so two nodes committing against the same base can't both advance the head — one wins, the other is
 * cleanly rejected as stale. No lost update, across the cluster.
 */
class JdbcHorizontalScaleSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryService nodeA;
    private RepositoryService nodeB;

    @BeforeEach
    void twoNodesOneDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-scale-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        nodeA = new RepositoryService(new JdbcPersistenceProvider(ds)).withCommitCoordinator(new JdbcCommitCoordinator(ds));
        nodeB = new RepositoryService(new JdbcPersistenceProvider(ds)).withCommitCoordinator(new JdbcCommitCoordinator(ds));
    }

    @Test
    void workCommittedOnOneNodeIsVisibleAndBuildableFromAnother() {
        // A client on node A shares the library and retitles a book.
        Version v0 = nodeA.share(PROJECT, library(), log);
        Version v1 = nodeA.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("Grimms' Fairy Tales (annotated)"), log);

        // A client on node B — a different server instance — checks out and already sees node A's commit.
        CheckoutResult onB = nodeB.checkout(PROJECT);
        assertEquals(v1.id(), onB.version());
        assertEquals("Grimms' Fairy Tales (annotated)", onB.project().element(book).getAttribute("title"));

        // Node B commits on top; the change lands in the shared store.
        Version v2 = nodeB.commit(PROJECT, Branch.DEFAULT, onB.version(), retitle("Grimms' Fairy Tales (2nd ed.)"), log);

        // Back on node A, the very next checkout carries node B's commit — one shared history, either node.
        CheckoutResult onA = nodeA.checkout(PROJECT);
        assertEquals(v2.id(), onA.version());
        assertEquals("Grimms' Fairy Tales (2nd ed.)", onA.project().element(book).getAttribute("title"));
        assertEquals(3, nodeA.getHistory(PROJECT, Branch.DEFAULT).size()); // v0 + v1 + v2
        assertEquals(3, nodeB.getHistory(PROJECT, Branch.DEFAULT).size());
    }

    @Test
    void concurrentCommitsAcrossNodesAreSerializedByTheSharedCoordinator() throws Exception {
        Version v0 = nodeA.share(PROJECT, library(), log);

        // Two nodes commit against the same base at once, lined up on a barrier.
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> a = pool.submit(commitTask(nodeA, v0.id(), "from node A", barrier));
            Future<String> b = pool.submit(commitTask(nodeB, v0.id(), "from node B", barrier));
            List<String> outcomes = List.of(a.get(), b.get());
            // The fleet-wide critical section lets exactly one win; the other is cleanly rejected as stale.
            assertEquals(1, outcomes.stream().filter("OK"::equals).count(), outcomes.toString());
            assertEquals(1, outcomes.stream().filter("REJECTED"::equals).count(), outcomes.toString());
        } finally {
            pool.shutdownNow();
        }

        // The shared history advanced by exactly one version — no lost update across the cluster.
        assertEquals(2, nodeA.getHistory(PROJECT, Branch.DEFAULT).size());
        String title = (String) nodeB.checkout(PROJECT).project().element(book).getAttribute("title");
        assertTrue(title.equals("from node A") || title.equals("from node B"), title);
    }

    @Test
    void aStaleCommitFromAnotherNodeIsRejected() {
        Version v0 = nodeA.share(PROJECT, library(), log);
        nodeA.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("node A wins"), log); // head → v1

        // Node B still holds the old base; the shared head check rejects it (it must checkout/update first).
        assertThrows(CommitRejectedException.class,
                () -> nodeB.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("node B is stale"), log));
    }

    // ---- helpers ---------------------------------------------------------------

    private Callable<String> commitTask(RepositoryService node, VersionId base, String title, CyclicBarrier barrier) {
        return () -> {
            barrier.await();
            try {
                node.commit(PROJECT, Branch.DEFAULT, base, retitle(title), log);
                return "OK";
            } catch (CommitRejectedException rejected) {
                return "REJECTED";
            }
        };
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
