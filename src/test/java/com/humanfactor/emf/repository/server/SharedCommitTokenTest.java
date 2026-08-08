package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.commit.JdbcCommitTokenStore;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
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
import com.humanfactor.emf.repository.api.CommitRejectedException;

/**
 * Idempotent commit exactly-once across a fleet (spec §14.3): two {@link RepositoryService}s
 * standing in for two nodes share one datastore, one {@link JdbcCommitCoordinator}, and one
 * {@link JdbcCommitTokenStore}. A commit retried on a <em>different</em> node with the same token
 * returns the original version instead of appending a duplicate — the exactly-once guarantee that
 * a per-node token map cannot make fleet-wide.
 */
class SharedCommitTokenTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private RepositoryService nodeA;
    private RepositoryService nodeB;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:ctoken-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        nodeA = node(ds);
        nodeB = node(ds);
    }

    /** A node: its own service/provider, all pointed at the one shared database. */
    private RepositoryService node(JdbcDataSource ds) {
        return new RepositoryService(new JdbcPersistenceProvider(ds))
                .withCommitCoordinator(new JdbcCommitCoordinator(ds))
                .withCommitTokenStore(new JdbcCommitTokenStore(ds));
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
    void aRetryOnAnotherNodeReturnsTheOriginalVersion() {
        Version v0 = nodeA.share("proj", bookProject(), log);
        CommitToken token = CommitToken.create();

        Version first = nodeA.commit("proj", Branch.DEFAULT, v0.id(), setTitle("EMF"), log, "alice", token);

        // The response was lost; the client retries against a different node with the same token.
        // Even though the base is now stale, the shared token store returns the original version.
        Version retry = nodeB.commit("proj", Branch.DEFAULT, v0.id(), setTitle("EMF"), log, "alice", token);

        assertEquals(first.id(), retry.id());                       // exactly-once, no duplicate
        assertEquals(2, nodeB.getHistory("proj", Branch.DEFAULT).size()); // v0 + one commit only
    }

    @Test
    void concurrentSameTokenCommitsBothDeduplicateToTheSameVersion() throws Exception {
        // The hardest fleet case: two nodes fire the SAME token concurrently (a retry racing its original).
        // The shared coordinator serializes them — one appends and records the token, the other finds it and
        // returns that version. Both racers get the identical version, exactly one append, and neither is
        // rejected (unlike a different-token race, where the loser fails the base check).
        Version v0 = nodeA.share("proj", bookProject(), log);
        CommitToken token = CommitToken.create();

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<VersionId> fa = pool.submit(commitTask(nodeA, v0.id(), token, barrier));
            Future<VersionId> fb = pool.submit(commitTask(nodeB, v0.id(), token, barrier));
            assertEquals(fa.get(), fb.get(), "both racers return the identical, deduplicated version");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(2, nodeA.getHistory("proj", Branch.DEFAULT).size(), "exactly one version was appended");
    }

    private Callable<VersionId> commitTask(RepositoryService node, VersionId base, CommitToken token,
                                           CyclicBarrier barrier) {
        return () -> {
            barrier.await(); // line both commits up on the same base, under the same token
            return node.commit("proj", Branch.DEFAULT, base, setTitle("EMF"), log, "alice", token).id();
        };
    }

    @Test
    void aStaleCommitWithoutTheTokenIsStillRejectedAcrossNodes() {
        Version v0 = nodeA.share("proj", bookProject(), log);
        nodeA.commit("proj", Branch.DEFAULT, v0.id(), setTitle("EMF"), log, "alice", CommitToken.create());

        // A different token at the same (now-stale) base is a genuine new commit → rejected.
        assertThrows(CommitRejectedException.class,
                () -> nodeB.commit("proj", Branch.DEFAULT, v0.id(), setTitle("other"), log, "bob", CommitToken.create()));
    }
}
