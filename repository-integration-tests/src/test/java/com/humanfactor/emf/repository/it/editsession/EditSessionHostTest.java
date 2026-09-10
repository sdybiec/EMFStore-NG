package com.humanfactor.emf.repository.it.editsession;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.server.EditSession.UpdateOutcome;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.server.EditSession;
import com.humanfactor.emf.repository.editsession.EditSessionUnavailableException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier B, build-out step 1 — the headless {@link EditSessionHost} multiplex (design note
 * {@code docs/design/tier-b-buildout.md}). Drives many server-hosted {@link EditSession}s programmatically (no
 * browser) to prove the properties the tier depends on: isolation, bounding, idle eviction, reattach, and
 * concurrent sessions coordinating correctly through the shared repository.
 */
class EditSessionHostTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    /**
     * The retry policy for the concurrent-commit test, whose sessions are released from a barrier together.
     *
     * <p>It used to be fifty immediate attempts with no wait, which is the shape measured leaving 98 of 100
     * contending clients landing nothing. At four sessions on an in-memory server it happened to converge anyway,
     * so the test stayed green — but a green test running the shape the SDK exists to prevent is a demonstration
     * pointed the wrong way, and this file is read as an example of driving {@code EditSession} concurrently.
     */
    private static final SyncRetry CONTENDED = SyncRetry.defaults()
            .withDeadline(Duration.ofSeconds(10))
            .withBackoff(Duration.ofMillis(1), Duration.ofMillis(25));

    private SecuredRepositoryService server;
    private AclAuthorizationStrategy acl;
    private SessionId alice;
    private SessionId bob;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);

        Session a = sessions.login(new Credentials("alice", "pw"));
        Session b = sessions.login(new Credentials("bob", "pw"));
        alice = a.id();
        bob = b.id();

        server.share(alice, "lib", library("orig"), LOG); // alice becomes owner
        acl.grant("lib", "bob", Role.WRITER);              // bob may edit too
    }

    @Test
    void sessionsOnDifferentProjectsAreIsolated() {
        server.share(alice, "docs", library("orig"), LOG);
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8);

        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", alice, "docs");
        a.editor().setAttribute(BOOK, "title", "A");
        b.editor().setAttribute(BOOK, "title", "B");
        a.commit(LOG);
        b.commit(LOG);

        assertEquals(2, host.openSessions());
        assertEquals("A", titleOf("lib"));
        assertEquals("B", titleOf("docs"));
        // Neither session's local model leaked into the other.
        assertEquals("A", a.project().element(BOOK).getAttribute("title"));
        assertEquals("B", b.project().element(BOOK).getAttribute("title"));
    }

    @Test
    void concurrentSessionsCoordinateThroughTheRepository() throws Exception {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8);
        int n = 4;
        CyclicBarrier barrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<Boolean>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(editTask(host, "s" + i, "k" + i, "v" + i, barrier)));
            }
            for (Future<Boolean> f : futures) {
                assertTrue(f.get(), "every concurrent session should land its edit");
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(n, host.openSessions());
        // All four independent edits survived the concurrent optimistic commits.
        var book = server.checkout(alice, "lib").project().element(BOOK);
        for (int i = 0; i < n; i++) {
            assertEquals("v" + i, book.getAttribute("k" + i), "edit k" + i + " must be present");
        }
    }

    private Callable<Boolean> editTask(EditSessionHost host, String key, String feature, String value,
                                       CyclicBarrier barrier) {
        return () -> {
            EditSession session = host.open(key, alice, "lib");
            barrier.await(); // line all sessions up so their commits actually contend
            session.editor().setAttribute(BOOK, feature, value);
            SyncRetry.Budget budget = CONTENDED.begin();
            while (budget.mayAttempt()) {
                budget.attempted();
                try {
                    session.commit(LOG);
                    return true;
                } catch (CommitRejectedException stale) {
                    session.update(); // the head moved — rebase this session's edit and retry
                    if (!budget.pause()) {
                        return false;
                    }
                }
            }
            return false;
        };
    }

    @Test
    void theHostIsBoundedAndRefusesBeyondCapacityWhenNoneAreIdle() {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 2, 60_000, new AbortOnHardConflictPolicy(),
                System::currentTimeMillis);
        host.open("a", alice, "lib");
        host.open("b", alice, "lib");

        assertThrows(EditSessionUnavailableException.class, () -> host.open("c", alice, "lib"));
        assertEquals(2, host.openSessions());
    }

    @Test
    void idleSessionsAreEvictedAndaTouchKeepsOneAlive() {
        AtomicLong now = new AtomicLong(0);
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 2, 1_000, new AbortOnHardConflictPolicy(), now::get);

        host.open("a", alice, "lib"); // last access = 0
        host.open("b", alice, "lib");
        now.set(800);
        host.get("a"); // touch a → last access = 800
        now.set(1_500); // cutoff = 500: b (0) is idle, a (800) is not
        assertEquals(1, host.evictExpired());
        assertEquals(1, host.openSessions());
        assertTrue(host.keys().contains("a"));

        // Once a also idles out, its slot frees and a new session opens.
        now.set(3_000);
        assertEquals(1, host.evictExpired());
        host.open("c", alice, "lib");
        assertEquals(1, host.openSessions());
    }

    @Test
    void reattachReturnsTheSameSessionWithPendingIntact() {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 4);
        EditSession first = host.open("a", alice, "lib");
        first.editor().setAttribute(BOOK, "title", "dirty");
        assertTrue(first.hasPendingOperations());

        EditSession again = host.open("a", alice, "lib");
        assertSame(first, again, "a returning client resumes its session");
        assertTrue(again.hasPendingOperations());
        assertEquals(1, host.openSessions());
    }

    @Test
    void evictionDropsUncommittedEditsButKeepsCommittedState() {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 4);
        EditSession session = host.open("a", alice, "lib");
        session.editor().setAttribute(BOOK, "title", "dirty"); // never committed
        assertTrue(host.close("a"));

        // The repository is untouched, and a fresh session sees no leftover pending edits.
        assertEquals("orig", titleOf("lib"));
        EditSession reopened = host.open("a", alice, "lib");
        assertFalse(reopened.hasPendingOperations());
        assertEquals("orig", reopened.project().element(BOOK).getAttribute("title"));
    }

    @Test
    void aCommitInOneSessionIsVisibleToAnotherViaUpdate() {
        EditSessionHost host = new EditSessionHost(new ClientEditSessionSdkFactory(), server, 4);
        EditSession a = host.open("a", alice, "lib");
        EditSession b = host.open("b", bob, "lib");

        a.editor().setAttribute(BOOK, "title", "from-A");
        a.commit(LOG);

        assertEquals(UpdateOutcome.FAST_FORWARDED, b.update()); // b had no local edits
        assertEquals("from-A", b.project().element(BOOK).getAttribute("title"));
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library(String title) {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", title);
        project.addElement(book);
        return project;
    }

    private String titleOf(String projectId) {
        return String.valueOf(server.checkout(alice, projectId).project().element(BOOK).getAttribute("title"));
    }
}
