package com.humanfactor.emf.repository.it.editsession;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.server.EditSession.UpdateOutcome;
import com.humanfactor.emf.repository.editsession.SessionEvent.Kind;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.server.EditSession;
import com.humanfactor.emf.repository.editsession.SessionEvent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier B, build-out step 2 — the push channel (design note {@code docs/design/tier-b-buildout.md}). A
 * server-hosted {@link EditSession} pushes hints to its view: its own {@code EDITED}/{@code COMMITTED}/{@code
 * UPDATED} transitions, and {@code REMOTE_ADVANCED} when a peer moves the branch head — over the existing
 * {@code event/NotificationTransport}. Verifies the hint-then-pull loop headless, before any browser view.
 */
class EditSessionPushTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private SecuredRepositoryService server;
    private EditSessionHost host;
    private InMemoryNotificationTransport transport;
    private SessionId alice;
    private SessionId bob;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        transport = new InMemoryNotificationTransport();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(transport), sessions, acl);
        host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8).withNotifications(transport);

        alice = sessions.login(new Credentials("alice", "pw")).id();
        bob = sessions.login(new Credentials("bob", "pw")).id();
        server.share(alice, "lib", library(), LOG);
        acl.grant("lib", "bob", Role.WRITER);
    }

    @Test
    void aPeerCommitHintsOtherSessionsButNotTheCommitter() {
        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", bob, "lib");
        List<SessionEvent> aEvents = collect(a);
        List<SessionEvent> bEvents = collect(b);

        a.editor().setAttribute(BOOK, "title", "from-A");
        VersionId v = a.commit(LOG);
        settle(); // the hint is fanned out off the committing thread

        // The peer is hinted to update; the committer is not told about its own commit.
        assertTrue(bEvents.stream().anyMatch(e -> e.kind() == Kind.REMOTE_ADVANCED && e.head().equals(v)));
        assertFalse(aEvents.stream().anyMatch(e -> e.kind() == Kind.REMOTE_ADVANCED));
        assertTrue(aEvents.stream().anyMatch(e -> e.kind() == Kind.COMMITTED && e.head().equals(v)));
    }

    @Test
    void aSessionEmitsItsOwnLifecycleEventsInOrder() {
        EditSession a = host.open("a", alice, "lib");
        List<SessionEvent> events = collect(a);

        a.editor().setAttribute(BOOK, "title", "x");
        a.commit(LOG);

        assertEquals(List.of(Kind.EDITED, Kind.COMMITTED), kinds(events));
    }

    @Test
    void updateEmitsUpdatedNotEdited() {
        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", bob, "lib"); // opened at the old base, so it is behind after a commits
        a.editor().setAttribute(BOOK, "title", "from-A");
        a.commit(LOG);

        // a's commit hints its peers with REMOTE_ADVANCED, and that hint is dispatched *asynchronously*, so
        // `commit` returning does not mean it has been delivered. Subscribing straight afterwards is therefore a
        // race: the dispatcher reads the subscriber list when it runs, so a late fan-out lands on a subscriber that
        // registered after the commit, and the capture is [REMOTE_ADVANCED, UPDATED] instead of [UPDATED]. That is
        // what made this test intermittent under load (recorded as owed in the audit ledger) — the setup was
        // missing a barrier, not the assertion being too strict. Draining first makes the comment below true.
        settle();

        List<SessionEvent> events = collect(b); // subscribe after the hint has drained → capture only the update
        assertEquals(UpdateOutcome.FAST_FORWARDED, b.update());

        assertEquals(List.of(Kind.UPDATED), kinds(events),
                "an update emits UPDATED and never EDITED — a remote-driven pull is not a local edit");
        assertEquals("from-A", b.project().element(BOOK).getAttribute("title"));
    }

    @Test
    void aHintDrivesTheViewToPullAuthoritativeState() {
        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", bob, "lib");
        // The "view": on a remote-advanced hint, pull authoritative state into the session.
        b.subscribe(event -> {
            if (event.kind() == Kind.REMOTE_ADVANCED) {
                b.update();
            }
        });

        a.editor().setAttribute(BOOK, "title", "from-A");
        a.commit(LOG);
        settle(); // b's pull runs on the dispatch thread, so wait for the dispatch rather than for a clock

        // The hint fired and b re-pulled, so b's model already reflects the peer's commit — no manual update.
        assertEquals("from-A", b.project().element(BOOK).getAttribute("title"));
        assertEquals(a.baseVersion(), b.baseVersion()); // both now at the peer's committed head
    }

    @Test
    void unsubscribeStopsDelivery() {
        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", bob, "lib");
        List<SessionEvent> events = new CopyOnWriteArrayList<>();
        EditSession.Subscription sub = b.subscribe(events::add);
        sub.close();

        a.editor().setAttribute(BOOK, "title", "from-A");
        a.commit(LOG);

        assertTrue(events.isEmpty(), "a closed subscription receives no further hints");
    }

    @Test
    void editHintsAreOnePerTopLevelOperationIncludingComposites() {
        EditSession a = host.open("a", alice, "lib");
        List<SessionEvent> events = collect(a);

        a.editor().setAttribute(BOOK, "x", "1"); // 1 EDITED
        a.editor().setAttribute(BOOK, "y", "2"); // 1 EDITED
        a.editor().beginComposite();
        a.editor().setAttribute(BOOK, "p", "3");
        a.editor().setAttribute(BOOK, "q", "4");
        a.editor().endComposite();               // 1 EDITED — one composite = one top-level record

        assertEquals(3, events.stream().filter(e -> e.kind() == Kind.EDITED).count());
    }

    // ---- helpers ---------------------------------------------------------------

    private static List<SessionEvent> collect(EditSession session) {
        List<SessionEvent> events = new CopyOnWriteArrayList<>();
        session.subscribe(events::add);
        return events;
    }

    private static List<Kind> kinds(List<SessionEvent> events) {
        return events.stream().map(SessionEvent::kind).toList();
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        return project;
    }

    /**
     * Waits for every published version event to have been fanned out. Dispatch is deliberately off the committing
     * thread — a slow subscriber must not add commit latency — so a test that commits and then asserts on a hint
     * has to wait for it. Bounded wait on the queue draining, never a sleep.
     */
    private void settle() {
        try {
            assertTrue(transport.awaitDelivered(java.time.Duration.ofSeconds(10)),
                    "version events must be dispatched");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for version-event dispatch", e);
        }
    }
}
