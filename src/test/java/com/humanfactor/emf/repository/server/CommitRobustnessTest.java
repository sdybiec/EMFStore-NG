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
import com.humanfactor.emf.repository.validation.ValidationException;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void commitPublishesVersionEvent() {
        InMemoryNotificationTransport transport = new InMemoryNotificationTransport();
        server.withNotifications(transport);
        List<VersionEvent> received = new ArrayList<>();
        transport.subscribe(P, received::add);

        Version v1 = server.commit(P, Branch.DEFAULT, v0.id(), setTitle(null, "A"), log, "u", null);
        assertEquals(1, received.size());
        assertEquals(v1.id(), received.get(0).version());
    }
}
