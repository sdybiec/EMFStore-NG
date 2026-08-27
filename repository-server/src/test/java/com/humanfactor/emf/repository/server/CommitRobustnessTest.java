package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Trust-boundary validation (§14.1), idempotent commit (§14.3), eventing (§14.5). */
class CommitRobustnessTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId ghost = ModelElementId.fromString("ghost");
    private final LogMessage log = new LogMessage("u", Instant.EPOCH, "m");

    private RepositoryService server;
    private Version v0;

    @BeforeEach
    void setUp() {
        server = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        v0 = server.share(P, initial, log);
    }

    private ChangePackage setTitle(Object oldV, Object newV) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", oldV, newV)), log);
    }

    @Test
    void invalidChangePackageIsRejectedAtTrustBoundary() {
        // operation on an element that does not exist and is never created
        ChangePackage bad = new ChangePackage(
                List.of(new AttributeOperation(ghost, "x", null, "y")), log);
        assertThrows(ValidationException.class,
                () -> server.commit(P, Branch.DEFAULT, v0.id(), bad, log));
    }

    @Test
    void repeatedTokenCommitsExactlyOnce() {
        CommitToken token = CommitToken.create();
        Version first = server.commit(P, Branch.DEFAULT, v0.id(), setTitle(null, "A"), log, "u", token);
        // a retry with the same token (e.g. after a lost response) returns the same version
        Version retry = server.commit(P, Branch.DEFAULT, v0.id(), setTitle(null, "A"), log, "u", token);
        assertSame(first, retry);
        assertEquals(2, server.getHistory(P, Branch.DEFAULT).size()); // v0 + one commit only
    }

    @Test
    void aRetriedCanonizedCommitDeduplicatesToTheSameVersion() {
        // What SynchronizationController.doCommit sends over the wire: the canonized form of local pending.
        List<AbstractOperation> pending = List.of(
                new AttributeOperation(book, "title", null, "a"),
                new AttributeOperation(book, "title", "a", "b"));
        ChangePackage cp = new ChangePackage(Canonization.canonize(pending), log);
        assertEquals(List.of(new AttributeOperation(book, "title", null, "b")), cp.operations(),
                "the two sequential sets canonize to one");

        CommitToken token = CommitToken.create();
        Version first = server.commit(P, Branch.DEFAULT, v0.id(), cp, log, "u", token);

        // Retry after a lost response: the base is now stale (head advanced), but the same token dedups —
        // and because canonization is deterministic over the unchanged pending, the retried package is
        // byte-for-byte the one already committed, so there is no divergence between client and server.
        ChangePackage cpRetry = new ChangePackage(Canonization.canonize(pending), log);
        assertEquals(cp.operations(), cpRetry.operations(), "canonization is deterministic across retries");
        Version retry = server.commit(P, Branch.DEFAULT, v0.id(), cpRetry, log, "u", token);

        assertSame(first, retry, "same token → same version despite the now-stale base");
        assertEquals(2, server.getHistory(P, Branch.DEFAULT).size(), "no duplicate version was appended");
    }

    @Test
    void commitPublishesVersionEvent() throws InterruptedException {
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        server.withNotifications(transport);
        List<VersionEvent> received = java.util.Collections.synchronizedList(new ArrayList<>());
        transport.subscribe(P, received::add);

        Version v1 = server.commit(P, Branch.DEFAULT, v0.id(), setTitle(null, "A"), log, "u", null);

        // Fan-out is off the committing thread now, so this waits on the dispatch rather than sleeping — and
        // exercises the asynchronous path rather than opting out of it with the direct transport. This is the one
        // test in the reactor that published and asserted in the same breath; everything else already waited.
        assertTrue(transport.awaitDelivered(java.time.Duration.ofSeconds(10)), "the event must be dispatched");
        assertEquals(1, received.size());
        assertEquals(v1.id(), received.get(0).version());
    }

    /**
     * The property that moving the fan-out bought: <b>a blocked subscriber costs the committing thread nothing.</b>
     *
     * <p>Asserted as a bounded wait on a condition — "the commit returned while the subscriber is still parked" —
     * rather than as a duration, which is the flaky shape. The commit runs on its own thread so that a synchronous
     * dispatch <em>fails</em> this at the timeout instead of hanging and then passing once the subscriber's own
     * wait expires.
     */
    @Test
    void aBlockedSubscriberDoesNotDelayTheCommit() throws InterruptedException {
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        server.withNotifications(transport);
        java.util.concurrent.CountDownLatch inSubscriber = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch releaseSubscriber = new java.util.concurrent.CountDownLatch(1);
        transport.subscribe(P, event -> {
            inSubscriber.countDown();
            try {
                // Longer than the assertions below, so the subscriber is provably still parked when they run.
                releaseSubscriber.await(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        java.util.concurrent.CountDownLatch commitReturned = new java.util.concurrent.CountDownLatch(1);
        Thread committer = new Thread(() -> {
            server.commit(P, Branch.DEFAULT, v0.id(), setTitle(null, "A"), log, "u", null);
            commitReturned.countDown();
        }, "committer");
        committer.start();

        assertTrue(inSubscriber.await(10, java.util.concurrent.TimeUnit.SECONDS), "the fan-out must have started");
        assertTrue(commitReturned.await(10, java.util.concurrent.TimeUnit.SECONDS),
                "the commit must return while the subscriber is still parked — dispatched synchronously it cannot");

        releaseSubscriber.countDown();
        committer.join(java.util.concurrent.TimeUnit.SECONDS.toMillis(10));
    }
}
