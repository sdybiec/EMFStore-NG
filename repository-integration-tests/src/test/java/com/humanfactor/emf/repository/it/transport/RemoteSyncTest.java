package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The full client sync protocol (spec §7) driven over the network unchanged: a
 * {@link SynchronizationController} uses a {@link RepositoryHttpClient} as its
 * {@code RepositoryEndpoint} — the same controller code that runs against the in-process
 * service now commits, updates, and locked-syncs across real HTTPS. This is the payoff of the
 * extracted interface: the controller is transport-agnostic.
 */
class RemoteSyncTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient loggedInClient() {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login("alice", "pw");
        return c;
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void controllerCommitsAndUpdatesThroughTheRemoteClient() {
        RepositoryHttpClient peer = loggedInClient();
        VersionId base = peer.share("proj", bookProject(), log);

        // Driver workspace: same initial state, based at v0, syncing through the remote client.
        RepositoryHttpClient driver = loggedInClient();
        ProjectSpace ps = new ProjectSpace("proj", bookProject(), base);
        SynchronizationController sync = new SynchronizationController(
                driver, ps, "trunk", new FineGrainedConflictDetection(), "driver-1");

        // Edit locally, then commit over the wire.
        AttributeOperation edit = new AttributeOperation(book, "title", null, "EMF");
        edit.apply(ps.project());
        ps.record(edit);
        CommitResult committed = sync.commit(log);
        assertEquals(CommitResult.Status.COMMITTED, committed.status());
        assertEquals("EMF", peer.checkout("proj", "trunk").project().element(book).getAttribute("title"));

        // A peer commits a remote change; the controller's update() pulls and applies it.
        VersionId head = peer.headOf("proj", "trunk");
        peer.commit("proj", "trunk", head,
                new ChangePackage(List.of(new AttributeOperation(book, "pages", null, "304")), log), log);

        UpdateResult updated = sync.update();
        assertEquals(UpdateResult.Status.UPDATED, updated.status());
        assertEquals("304", ps.project().element(book).getAttribute("pages"));
        assertEquals("EMF", ps.project().element(book).getAttribute("title")); // local edit retained
    }

    @Test
    void controllerLockedSyncThroughTheRemoteClient() {
        RepositoryHttpClient peer = loggedInClient();
        VersionId base = peer.share("proj", bookProject(), log);

        RepositoryHttpClient driver = loggedInClient();
        ProjectSpace ps = new ProjectSpace("proj", bookProject(), base);
        SynchronizationController sync = new SynchronizationController(
                driver, ps, "trunk", new FineGrainedConflictDetection(), "driver-1");

        // A concurrent remote edit (different feature) plus a local pending edit.
        VersionId head = peer.headOf("proj", "trunk");
        peer.commit("proj", "trunk", head,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "peer")), log), log);
        AttributeOperation local = new AttributeOperation(book, "subtitle", null, "local");
        local.apply(ps.project());
        ps.record(local);

        // sync = lock + update + commit, all over HTTPS through the remote client.
        SyncResult result = sync.sync(log);
        assertEquals(SyncResult.Status.SYNCED, result.status());

        var serverBook = peer.checkout("proj", "trunk").project().element(book);
        assertEquals("peer", serverBook.getAttribute("title"));      // remote edit integrated
        assertEquals("local", serverBook.getAttribute("subtitle"));  // local edit committed

        // The sync lock was released — the peer can now take and release it.
        assertDoesNotThrow(() -> peer.releaseLock("proj", peer.acquireLock("proj", "peer")));
    }
}
