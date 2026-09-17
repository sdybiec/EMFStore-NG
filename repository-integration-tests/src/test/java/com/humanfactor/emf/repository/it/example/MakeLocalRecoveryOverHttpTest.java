package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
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
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Make Local recovery loop, end to end over real HTTP. A project is shared to a live server and committed to
 * (the owner grant lets it WRITE); the server is then <b>reset</b> — a fresh, empty server stands in for the wiped
 * one, exactly what "Reset Local Vellum" leaves behind — and the now-stranded project can no longer be committed over
 * the wire. {@link WorkspaceView#makeLocal} demotes it back to a workspace-only LOCAL project, keeping its content,
 * and a re-Share puts it on the fresh server where commits work again. Every share/commit/checkout below is a real
 * request through {@link RepositoryHttpClient} to a {@link RepositoryHttpServer} that enforces ACLs.
 */
class MakeLocalRecoveryOverHttpTest {

    private static final String PROJECT = "gutenberg-library";
    private static final ModelElementId LIBRARY = ModelElementId.fromString("library");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    @Test
    void aStrandedProjectIsRecoveredByMakeLocalThenReShare(@TempDir Path workspaceRoot) {
        // ---- The workbench workspace (durable, client-side) — where makeLocal lives. ----
        WorkspaceView workspace = WorkspaceView.atRoot(workspaceRoot);
        workspace.restore();
        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(LIBRARY, "Library"));
        ProjectSpaceView node = workspace.createLocal(PROJECT, "Gutenberg Library", imported);
        say("imported a LOCAL project: " + node);

        // ---- 1) Share to the first server + commit an edit — over the wire, and it works. ----
        Server s1 = startServer();
        try {
            RepositoryHttpClient alice1 = login(s1, "alice");
            VersionId root1 = alice1.share(PROJECT, node.open().project(), LOG); // grants alice ADMIN (owner)
            ProjectSpaceView shared = workspace.share(PROJECT, "Gutenberg Library", node.open().project(),
                    root1, new ServerRef("local"));
            say("shared to server #1 at " + root1.value() + " → " + shared.state());
            assertEquals(ProjectState.SHARED, shared.state());

            shared.open().record(new AttributeOperation(LIBRARY, "name", null, "Gutenberg"));
            CommitResult first = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice1, shared.open()))
                    .commit("alice", "name the library");
            say("commit to server #1: " + first.status() + " → " + first.newVersion().value());
            assertTrue(first.isCommitted(), "the owner can WRITE while the server remembers the grant");

            // ---- 2) Reset: the server is wiped. A brand-new empty server stands in (Reset Local Vellum). ----
            // A fresh edit is now stranded — the project (and its owner grant) no longer exist on the server.
            shared.open().record(new AttributeOperation(LIBRARY, "note", null, "post-reset edit"));
            Server s2 = startServer();
            try {
                RepositoryHttpClient alice2 = login(s2, "alice");
                boolean blocked = commitIsBlocked(new CommitViewModel(PROJECT,
                        new ControllerSyncGateway(alice2, shared.open())));
                say("commit to the reset server #2: blocked=" + blocked);
                assertTrue(blocked, "a shared project cannot be committed once its server is gone");

                // ---- 3) Make Local: demote back to LOCAL, keeping the content + the stranded edit. ----
                ProjectSpaceView local = workspace.makeLocal(shared);
                say("makeLocal → " + local.state() + " (origin cleared=" + (local.handle().origin() == null)
                        + ", baseVersion=" + local.handle().baseVersion().value() + ")");
                assertEquals(ProjectState.LOCAL, local.state());
                assertTrue(local.handle().origin() == null, "the dead server lineage is cleared");
                assertTrue(local.open().project().contains(LIBRARY), "the content is preserved through the demotion");

                // ---- 4) Re-Share to the fresh server — over the wire — and commits work again. ----
                VersionId root2 = alice2.share(PROJECT, local.open().project(), LOG); // fresh v0 + owner grant
                ProjectSpaceView reshared = workspace.share(PROJECT, "Gutenberg Library", local.open().project(),
                        root2, new ServerRef("local"));
                say("re-shared to server #2 at " + root2.value() + " → " + reshared.state());
                assertEquals(ProjectState.SHARED, reshared.state());

                reshared.open().record(new AttributeOperation(LIBRARY, "name", null, "Gutenberg (recovered)"));
                CommitResult recovered = new CommitViewModel(PROJECT,
                        new ControllerSyncGateway(alice2, reshared.open())).commit("alice", "recovered commit");
                say("commit to server #2 after recovery: " + recovered.status()
                        + " → " + recovered.newVersion().value());
                assertTrue(recovered.isCommitted(), "WRITE is restored on the fresh server after re-share");

                // A fresh checkout from server #2 sees the recovered project — the content survived the whole loop.
                RepositoryHttpClient observer = login(s2, "alice");
                CheckoutResult fresh = observer.checkout(PROJECT, Branch.DEFAULT);
                assertTrue(fresh.project().contains(LIBRARY), "the recovered library round-trips from the fresh server");
                say("fresh checkout from server #2 contains the library — recovery complete");
            } finally {
                s2.http().stop();
            }
        } finally {
            s1.http().stop();
        }
        node.close();
    }

    /** Try to commit; report whether the server refused it (an over-the-wire error, or a non-committed result). */
    private static boolean commitIsBlocked(CommitViewModel commit) {
        try {
            return !commit.commit("alice", "edit after reset").isCommitted();
        } catch (RuntimeException refusedOverTheWire) {
            return true;
        }
    }

    // ---- a tiny real HTTP server with ACL enforcement + an alice/pw operator ----

    private record Server(RepositoryHttpServer http, URI uri) {}

    private static Server startServer() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        RepositoryHttpServer http = new RepositoryHttpServer(secured, sessions, 0).start();
        return new Server(http, URI.create("http://localhost:" + http.port()));
    }

    private static RepositoryHttpClient login(Server server, String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(server.uri(), HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    private static void say(String line) {
        System.out.println("[make-local] " + line);
    }
}
