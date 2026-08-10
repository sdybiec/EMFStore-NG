package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.version.Branch;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end M6 interactive merge over a real HTTP server, through the kit's {@link SyncGateway} + {@link MergeSession}:
 * two clients edit the same attribute, one commits, the other's {@code update()} returns {@code CONFLICT}, and the
 * conflict is resolved <em>choose-side</em> — closing the loop the kit previously left open (a {@code MergeSession}
 * with no wired path from an update conflict, and no way to apply the resolution). Verifies both sides win.
 */
class WorkbenchMergeOverHttpTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    /**
     * Sets up a two-sided conflict on {@code X.name}: A commits {@code name="from-A"}; B edits {@code name="from-B"}
     * locally and its {@code update()} returns CONFLICT. Returns B's gateway and space, left in the conflicted state.
     */
    private Conflicted conflictOnName() {
        RepositoryHttpClient a = login();
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        a.share("P", initial, LOG);

        RepositoryHttpClient b = login();
        CheckoutResult coA = a.checkout("P", Branch.DEFAULT);
        CheckoutResult coB = b.checkout("P", Branch.DEFAULT);
        ProjectSpace aSpace = new ProjectSpace("P", coA.project(), coA.version());
        ProjectSpace bSpace = new ProjectSpace("P", coB.project(), coB.version());

        aSpace.record(new AttributeOperation(X, "name", null, "from-A"));
        new ControllerSyncGateway(a, aSpace).commit(LOG);

        bSpace.record(new AttributeOperation(X, "name", null, "from-B"));
        SyncGateway bGateway = new ControllerSyncGateway(b, bSpace);
        assertEquals(UpdateResult.Status.CONFLICT, bGateway.update().status(), "B's local edit clashes with A's");
        return new Conflicted(bGateway, bSpace);
    }

    private record Conflicted(SyncGateway gateway, ProjectSpace space) {
    }

    @Test
    void keepTheirsAppliesTheIncomingSide() {
        Conflicted b = conflictOnName();

        ConflictInbox inbox = b.gateway().conflicts();
        MergeSession session = new MergeSession(inbox);
        assertTrue(session.hasConflicts());
        assertEquals(1, session.rows().size());
        assertFalse(session.isComplete(), "unresolved until a side is chosen");

        session.resolve(0, MergeChoice.ACCEPT_INCOMING); // Keep Their file/edit
        assertTrue(session.isComplete());

        UpdateResult result = b.gateway().resolveWith(session.prompt());
        assertEquals(UpdateResult.Status.MERGED, result.status());
        assertEquals("from-A", b.space().project().element(X).getAttribute("name"), "incoming side won");
    }

    @Test
    void keepMineAppliesTheLocalSide() {
        Conflicted b = conflictOnName();

        MergeSession session = new MergeSession(b.gateway().conflicts());
        session.keepAllLocal(); // Keep-All-Mine shortcut
        assertTrue(session.isComplete());

        UpdateResult result = b.gateway().resolveWith(session.prompt());
        assertEquals(UpdateResult.Status.MERGED, result.status());
        assertEquals("from-B", b.space().project().element(X).getAttribute("name"), "local side won");
    }

    @Test
    void anIncompleteSessionAbortsAndLeavesTheWorkspaceUntouched() {
        Conflicted b = conflictOnName();

        MergeSession session = new MergeSession(b.gateway().conflicts()); // no choice made
        UpdateResult result = b.gateway().resolveWith(session.prompt());

        // The merge did not apply: still CONFLICT and B's local edit survives in pending (record() queues but does
        // not apply, so the project never held "from-B" — the guarantee is that nothing was consumed or advanced).
        assertEquals(UpdateResult.Status.CONFLICT, result.status(), "an unresolved prompt aborts the merge");
        assertFalse(b.space().pendingOperations().isEmpty(), "B's local edit is still pending, not consumed");
    }
}
