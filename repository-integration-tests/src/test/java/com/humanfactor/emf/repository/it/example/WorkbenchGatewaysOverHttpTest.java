package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.acl.HttpAclGateway;
import com.humanfactor.emf.repository.clientkit.acl.LastAdminException;
import com.humanfactor.emf.repository.clientkit.acl.PermissionsModel;
import com.humanfactor.emf.repository.clientkit.history.HistoryModel;
import com.humanfactor.emf.repository.clientkit.history.HttpHistoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ModelRepositoriesModel;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the Vellum Workbench view-models over their <b>production gateway bindings</b> against a real HTTP
 * server: the M4 Model Repositories view, the M7 History Browser, the M8 Permissions dialog, and the M5 Commit
 * dialog — each through the HttpRepositoryGateway / HttpHistoryGateway / HttpAclGateway / ControllerSyncGateway.
 */
class WorkbenchGatewaysOverHttpTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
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

    private RepositoryHttpClient login(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    /** A ServerSession whose session id mirrors the given client's, so gateways authorize as that client. */
    private ServerSession connectionFor(RepositoryHttpClient client, String user) {
        String sid = client.login(user, "pw"); // idempotent re-login returns a usable session id
        ServerSession connection = new ServerSession(new ServerInfo("srv", "localhost", server.port(), Protocol.HTTPS, null));
        SessionAuthenticator auth = creds -> new SessionId(sid);
        connection.login(new Credentials(user, "pw"), auth);
        return connection;
    }

    @Test
    void modelRepositoriesViewOverHttpGateway(@TempDir Path workspaceRoot) {
        RepositoryHttpClient alice = login("alice");
        alice.share("P1", withElement(), LOG);
        alice.share("P2", withElement(), LOG);

        WorkspaceView workspace = WorkspaceView.atRoot(workspaceRoot);
        workspace.restore();
        ModelRepositoriesModel repos = new ModelRepositoriesModel(
                connectionFor(alice, "alice"), new HttpRepositoryGateway(alice), workspace);

        repos.refresh();
        assertEquals(2, repos.entries().size());
        assertFalse(repos.entries().get(0).checkedOutLocally());

        repos.deleteProject("P1", "P1");
        assertEquals(1, repos.entries().size());
        assertEquals("P2", repos.entries().get(0).projectId());
    }

    @Test
    void historyBrowserOverHttpGateway() {
        RepositoryHttpClient alice = login("alice");
        VersionId v0 = alice.share("P", withElement(), LOG);
        VersionId v1 = alice.commit("P", Branch.DEFAULT,
                v0, changePackage(), LOG, "alice").id();

        HistoryModel history = new HistoryModel(new HttpHistoryGateway(alice), "P", Branch.DEFAULT, v0);
        history.refresh();

        assertEquals(2, history.rows().size());
        assertTrue(history.rows().get(0).entry().isRoot());
        assertTrue(history.rows().get(1).isHead());
        assertEquals(v0, history.rows().get(1).entry().previous());
        assertEquals(1, history.compare(v0, v1).overallCount());
    }

    @Test
    void permissionsDialogOverHttpGateway() {
        RepositoryHttpClient alice = login("alice");
        alice.share("P", withElement(), LOG);

        PermissionsModel permissions = new PermissionsModel(new HttpAclGateway(alice), "P");
        permissions.refresh();
        assertEquals(Role.ADMIN, permissions.grants().get("alice"));

        permissions.grant("bob", Role.WRITER);
        assertEquals(Role.WRITER, permissions.grants().get("bob"));

        // The view-model blocks removing the last ADMIN before it reaches the server.
        assertFalse(permissions.canRevoke("alice"));
        assertThrows(LastAdminException.class, () -> permissions.revoke("alice"));
    }

    @Test
    void commitDialogOverControllerGateway() {
        RepositoryHttpClient alice = login("alice");
        alice.share("P", withElement(), LOG);

        CheckoutResult checkout = alice.checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());
        space.record(new AttributeOperation(X, "name", null, "n1"));

        CommitViewModel commit = new CommitViewModel("P", new ControllerSyncGateway(alice, space));
        assertTrue(commit.canCommit());
        assertEquals(1, commit.preview().overallCount());

        CommitResult result = commit.commit("alice", "set the name");
        assertTrue(result.isCommitted());
        assertEquals(List.of("set the name"), commit.previousMessages());
        assertFalse(commit.canCommit(), "pending cleared after commit");
        space.close();
    }

    private static InMemoryProject withElement() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(X, "Thing"));
        return project;
    }

    private static com.humanfactor.emf.repository.change.ChangePackage changePackage() {
        return new com.humanfactor.emf.repository.change.ChangePackage(
                List.of(new AttributeOperation(X, "name", null, "n1")), LOG);
    }
}
