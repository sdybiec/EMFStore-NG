package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.CommitRejectedException.Reason;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;

/**
 * A refused commit says <em>why</em>, in process and across the wire.
 *
 * <h2>The question this answers</h2>
 * EMFStore raises {@code ESUpdateRequiredException}, which means exactly one thing: your project is outdated.
 * Vellum raises {@code CommitRejectedException} for that <b>and</b> for "another client holds the sync lock", and
 * the two want opposite responses — the first <em>requires</em> an update before retrying, the second requires
 * waiting, because updating does not release someone else's lock.
 *
 * <p>Before {@link Reason} existed a client could not tell them apart at all. The type carried no discriminator;
 * {@code staleBase} received the expected and actual versions and formatted them into a message rather than
 * keeping them; both transports rebuilt the exception from that message alone; and
 * {@code SynchronizationController} then discarded even the message, returning a bare {@code REJECTED}. So the
 * advice on the type — "the client must update and retry" — was the only guidance available and was wrong for half
 * the cases it covered.
 *
 * <p>The ordering is worth knowing and is asserted below: the server checks the lock <b>before</b> the head, so a
 * client that is both stale and locked out is told {@code LOCKED}. The two conditions are not exclusive, only
 * ordered.
 */
class CommitRejectionReasonTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("system", Instant.EPOCH, "seed");

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return p;
    }

    private static ChangePackage edit(String value) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", null, value)), LOG);
    }

    /** In process, where nothing is serialized: both reasons, and the stale one keeps its versions. */
    @Test
    void inProcessARejectionNamesItsReasonAndAStaleOneKeepsItsVersions() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share("p", bookProject(), LOG).id();
        service.commit("p", Branch.DEFAULT, base, edit("A"), LOG, "alice", null); // head moves

        CommitRejectedException stale = assertThrows(CommitRejectedException.class,
                () -> service.commit("p", Branch.DEFAULT, base, edit("B"), LOG, "alice", null));
        assertEquals(Reason.STALE_BASE, stale.reason(), "a moved head is the update-required case");
        assertTrue(stale.isStaleBase());
        assertEquals(base, stale.expectedBase(), "the base the client tried is worth keeping, not just printing");
        assertNotNull(stale.actualHead(), "and so is the head it actually had to rebase onto");

        // Now the lock, with a base that is deliberately current, so LOCKED cannot be staleness in disguise.
        VersionId head = service.headOf("p", Branch.DEFAULT);
        LockToken held = service.acquireLock("p", "bob");
        try {
            CommitRejectedException locked = assertThrows(CommitRejectedException.class,
                    () -> service.commit("p", Branch.DEFAULT, head, edit("C"), LOG, "alice", null));
            assertEquals(Reason.LOCKED, locked.reason(),
                    "a commit refused while another client holds the sync lock is not an update-required case, and "
                            + "telling the client to update sends it to do the one thing that cannot help");
            assertTrue(locked.isLocked());
        } finally {
            service.releaseLock("p", held);
        }
    }

    /**
     * The lock is checked before the head, so a client that is both gets told LOCKED.
     *
     * <p>Not a defect, but a client that assumes a rejection reason is stable across retries will be surprised:
     * clearing the lock and retrying can surface a {@code STALE_BASE} the previous attempt never mentioned. Pinned
     * so the ordering is a documented property rather than an accident of the {@code if} sequence.
     */
    @Test
    void whenBothConditionsHoldTheLockIsReportedFirst() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share("p", bookProject(), LOG).id();
        service.commit("p", Branch.DEFAULT, base, edit("A"), LOG, "alice", null); // alice's base is now stale

        LockToken held = service.acquireLock("p", "bob");
        try {
            CommitRejectedException both = assertThrows(CommitRejectedException.class,
                    () -> service.commit("p", Branch.DEFAULT, base, edit("B"), LOG, "alice", null));
            assertEquals(Reason.LOCKED, both.reason(),
                    "stale AND locked reports LOCKED — the server checks the lock first");
        } finally {
            service.releaseLock("p", held);
        }

        // With the lock gone the same stale commit now reports the reason it always also had.
        CommitRejectedException stale = assertThrows(CommitRejectedException.class,
                () -> service.commit("p", Branch.DEFAULT, base, edit("B"), LOG, "alice", null));
        assertEquals(Reason.STALE_BASE, stale.reason(), "the staleness was there all along, behind the lock");
    }

    /** Across HTTPS, where the exception is rebuilt from a status line: the reason must survive. */
    @Test
    void theReasonSurvivesTheHttpTransport() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());

        RepositoryHttpServer server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        try {
            RepositoryHttpClient alice = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + server.port()), tls);
            alice.login("alice", "pw");
            VersionId base = alice.share("p", bookProject(), LOG);
            alice.commit("p", Branch.DEFAULT, base, edit("A"), LOG); // head moves

            CommitRejectedException stale = assertThrows(CommitRejectedException.class,
                    () -> alice.commit("p", Branch.DEFAULT, base, edit("B"), LOG));
            assertEquals(Reason.STALE_BASE, stale.reason(),
                    "the reason must cross the wire. Both transports used to rebuild this exception from its "
                            + "message alone, so every remote rejection arrived indistinguishable from every other "
                            + "— which is what forced clients to guess, or to treat a held lock as staleness");

            // The lock must be held by a genuinely different session: server-side the owner is taken from the
            // caller's session, not the argument, so alice locking "as bob" would still be alice — and a commit by
            // the lock's own holder is not refused at all.
            alice.grantRole("p", "bob", Role.WRITER);
            RepositoryHttpClient bob = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + server.port()), tls);
            bob.login("bob", "pw");

            VersionId head = alice.headOf("p", Branch.DEFAULT);
            LockToken held = bob.acquireLock("p", "bob");
            try {
                CommitRejectedException locked = assertThrows(CommitRejectedException.class,
                        () -> alice.commit("p", Branch.DEFAULT, head, edit("C"), LOG));
                assertEquals(Reason.LOCKED, locked.reason(), "and a lock refusal must not arrive as staleness");
            } finally {
                bob.releaseLock("p", held);
            }
        } finally {
            server.stop();
        }
    }
}
