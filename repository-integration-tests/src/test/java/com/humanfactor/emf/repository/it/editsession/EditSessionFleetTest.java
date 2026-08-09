package com.humanfactor.emf.repository.it.editsession;

import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.SessionEvent.Kind;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.server.EditSession;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.editsession.SessionEvent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier B, build-out step 4 — fleet hardening ({@link EditSessionHost}, design note
 * {@code docs/design/tier-b-buildout.md}). Sessions are capped per node through the shared
 * {@code protocol/LoadShedder} (with its backpressure metrics); a draining node refuses new sessions and, once
 * drained, hints open views to relocate; and a view relocates to another node by replaying its uncommitted
 * edits onto a fresh session at the committed head.
 */
class EditSessionFleetTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private SecuredRepositoryService server;
    private SessionId alice;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);
        alice = sessions.login(new Credentials("alice", "pw")).id();
        server.share(alice, "lib", library(), LOG);
    }

    @Test
    void sessionsAreCappedAndBackpressureIsReported() {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 2, 60_000, new AbortOnHardConflictPolicy(),
                System::currentTimeMillis);

        host.open("a", alice, "lib");
        host.open("b", alice, "lib");
        assertEquals(1.0, host.saturation());
        assertEquals(2, host.admittedSessions());

        assertThrows(EditSessionUnavailableException.class, () -> host.open("c", alice, "lib"));
        assertEquals(1, host.sheddedSessions());

        host.close("a");
        assertEquals(0.5, host.saturation());
        host.open("c", alice, "lib"); // the freed slot admits a new session
        assertEquals(2, host.openSessions());
        assertEquals(3, host.admittedSessions());
    }

    @Test
    void aDrainingNodeRefusesNewSessionsButStillReattachesExistingOnes() {
        NodeHealth health = new NodeHealth();
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8).withHealth(health);
        EditSession a = host.open("a", alice, "lib");

        health.beginDrain(); // new commits refused fleet-wide; new edit sessions should route elsewhere

        assertSame(a, host.open("a", alice, "lib"), "a current client keeps working during drain");
        assertThrows(EditSessionUnavailableException.class, () -> host.open("b", alice, "lib"));
    }

    @Test
    void drainCompletionHintsOpenViewsToRelocate() {
        NodeHealth health = new NodeHealth();
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8).withHealth(health);
        List<SessionEvent> aEvents = collect(host.open("a", alice, "lib"));
        List<SessionEvent> bEvents = collect(host.open("b", alice, "lib"));

        health.completeDrain(); // RUNNING → DRAINING → DRAINED, running the drain hooks once

        assertTrue(aEvents.stream().anyMatch(e -> e.kind() == Kind.RELOCATING));
        assertTrue(bEvents.stream().anyMatch(e -> e.kind() == Kind.RELOCATING));
    }

    @Test
    void aViewRelocatesToAnotherNodeByReplayingUncommittedEdits() {
        // Two hosts over one repository stand in for two fleet nodes.
        NodeHealth healthA = new NodeHealth();
        EditSessionHost nodeA = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8).withHealth(healthA);
        EditSessionHost nodeB = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8);

        EditSession onA = nodeA.open("v", alice, "lib");
        onA.editor().setAttribute(BOOK, "title", "wip"); // uncommitted — lives only in node A's session

        // Node A drains: the view is hinted to relocate, and node A discards the session.
        List<SessionEvent> events = collect(onA);
        healthA.completeDrain();
        assertTrue(events.stream().anyMatch(e -> e.kind() == Kind.RELOCATING));
        nodeA.close("v");

        // The view reconnects to node B (a fresh session at the committed head) and replays its buffered edit.
        EditSession onB = nodeB.open("v", alice, "lib");
        assertEquals("orig", onB.project().element(BOOK).getAttribute("title")); // fresh at head, no leftover
        onB.editor().setAttribute(BOOK, "title", "wip"); // the view replays what it had optimistically applied
        onB.commit(LOG);

        // The work survived the node drain — it committed from node B.
        assertEquals("wip", String.valueOf(
                server.checkout(alice, "lib").project().element(BOOK).getAttribute("title")));
    }

    // ---- helpers ---------------------------------------------------------------

    private static List<SessionEvent> collect(EditSession session) {
        List<SessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);
        return events;
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        return project;
    }
}
