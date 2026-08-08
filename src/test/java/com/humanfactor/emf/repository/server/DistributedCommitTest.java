package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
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
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Commit-under-lock in a single distributed critical section (spec §7.1, §14.8): two
 * {@link RepositoryService}s standing in for two nodes share one datastore and one
 * {@link JdbcCommitCoordinator}. The coordinator serializes the commit critical section fleet-wide
 * via a database row lock, so concurrent commits against the same base cannot both advance the
 * head — one wins, the other is cleanly rejected as stale (no lost update).
 */
class DistributedCommitTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private RepositoryService nodeA;
    private RepositoryService nodeB;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:dcommit-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        // Two nodes: separate services/providers, one shared database and one shared coordinator table.
        nodeA = new RepositoryService(new JdbcPersistenceProvider(ds))
                .withCommitCoordinator(new JdbcCommitCoordinator(ds));
        nodeB = new RepositoryService(new JdbcPersistenceProvider(ds))
                .withCommitCoordinator(new JdbcCommitCoordinator(ds));
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage setTitle(String value) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, value)), log);
    }

    @Test
    void aCommitOnOneNodeMakesTheOtherNodesBaseStale() {
        Version v0 = nodeA.share("proj", bookProject(), log);
        nodeA.commit("proj", Branch.DEFAULT, v0.id(), setTitle("A"), log); // advances head to v1

        // Node B still thinks the base is v0 → the shared head check rejects it.
        assertThrows(CommitRejectedException.class,
                () -> nodeB.commit("proj", Branch.DEFAULT, v0.id(), setTitle("B"), log));
    }

    @Test
    void concurrentCommitsAgainstTheSameBaseAreSerialized() throws Exception {
        Version v0 = nodeA.share("proj", bookProject(), log);

        CyclicBarrier barrier = new CyclicBarrier(2);
        Callable<String> commitA = commitTask(nodeA, v0.id(), "A", barrier);
        Callable<String> commitB = commitTask(nodeB, v0.id(), "B", barrier);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> fa = pool.submit(commitA);
            Future<String> fb = pool.submit(commitB);
            List<String> outcomes = List.of(fa.get(), fb.get());

            // Exactly one commit wins; the other is rejected as stale — never a lost update.
            assertEquals(1, outcomes.stream().filter(o -> o.equals("OK")).count(), outcomes.toString());
            assertEquals(1, outcomes.stream().filter(o -> o.equals("REJECTED")).count(), outcomes.toString());
        } finally {
            pool.shutdownNow();
        }

        // The history advanced by exactly one version, and the head carries the winner's change.
        List<Version> history = nodeA.getHistory("proj", Branch.DEFAULT);
        assertEquals(2, history.size()); // v0 + one commit
        String title = (String) nodeA.checkout("proj").project().element(book).getAttribute("title");
        assertTrue(title.equals("A") || title.equals("B"), title);
    }

    private Callable<String> commitTask(RepositoryService node, VersionId base, String value, CyclicBarrier barrier) {
        return () -> {
            barrier.await(); // line both commits up on the same base
            try {
                node.commit("proj", Branch.DEFAULT, base, setTitle(value), log);
                return "OK";
            } catch (CommitRejectedException rejected) {
                return "REJECTED";
            }
        };
    }
}
