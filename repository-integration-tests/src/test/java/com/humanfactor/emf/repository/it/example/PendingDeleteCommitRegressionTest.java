package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression coverage for the "Could not commit — delete of unknown element" report: uncommitted deletes on a
 * checked-out project must commit cleanly, both after a restart and when the pending log happens to hold a duplicate
 * delete of the same element.
 *
 * <p>Two fixes are exercised: (1) {@code ProjectSpace.record} applies each op to the live project, so the model state
 * is {@code base + pending} even before a restart (a re-materialized editor no longer shows an already-deleted
 * element, which is what let one get deleted twice); (2) {@code Canonization} drops a redundant second delete, so a
 * pending log that already contains one (recorded before the fix) still commits instead of being rejected wholesale.
 */
class PendingDeleteCommitRegressionTest {

    private static final String PROJECT = "gutenberg-library";
    private static final ModelElementId LIB = ModelElementId.fromString("library");
    private static final ModelElementId W1 = ModelElementId.fromString("writer-1");
    private static final ModelElementId W2 = ModelElementId.fromString("writer-2");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    @Test
    void uncommittedDeletesApplyToTheLiveStateSurviveARestartAndCommit(@TempDir Path root) {
        RepositoryHttpServer server = startServer();
        try {
            URI baseUri = URI.create("http://localhost:" + server.port());
            RepositoryHttpClient alice = login(baseUri, "alice");
            alice.share(PROJECT, seed(), LOG);

            WorkspaceView workspace = WorkspaceView.atRoot(root);
            workspace.restore();
            CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
            ProjectSpaceView node = workspace.checkout(PROJECT, PROJECT, checkout, new ServerRef("srv"));
            workspace.persist();

            // Uncommitted deletes of both writers (recorded straight onto the space, as the durable pending log holds
            // them across a session).
            ProjectSpace space = node.open();
            space.record(new CreateDeleteOperation(space.project().element(W1), true));
            space.record(new CreateDeleteOperation(space.project().element(W2), true));

            // Restart: recover from the durable store; the deletes replay onto the base.
            //
            // The pre-restart session is closed first, because that is what a restart IS. Left open, two spaces
            // hold the same pending.log and the commit below renames over a file the first one still has — legal
            // on Linux, AccessDeniedException on Windows, and the reason this test was red on windows-build.
            space.close();

            WorkspaceView restarted = WorkspaceView.atRoot(root);
            restarted.restore();
            ProjectSpace restored = restarted.project(PROJECT).orElseThrow().open();
            assertFalse(restored.project().contains(W1) || restored.project().contains(W2),
                    "the recovered project reflects the uncommitted deletes");
            assertEquals(2, restored.pendingOperations().size(), "both deletes survived the restart");

            // A further edit, then commit — the carried-over deletes plus the new edit go up cleanly.
            restored.record(new AttributeOperation(LIB, "name", "Library", "Gutenberg Library"));
            CommitResult result = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice, restored))
                    .commit("alice", "delete two writers and rename");
            assertTrue(result.isCommitted(), "the carried-over deletes plus the new edit commit cleanly");

            CheckoutResult after = login(baseUri, "alice").checkout(PROJECT, Branch.DEFAULT);
            assertFalse(after.project().contains(W1) || after.project().contains(W2),
                    "both writers are deleted on the server after the commit");
            node.close();
            restored.close();
        } finally {
            server.stop();
        }
    }

    @Test
    void aDuplicateDeleteInThePendingLogIsHealedByCanonizationAndCommits(@TempDir Path root) {
        RepositoryHttpServer server = startServer();
        try {
            URI baseUri = URI.create("http://localhost:" + server.port());
            RepositoryHttpClient alice = login(baseUri, "alice");
            alice.share(PROJECT, seed(), LOG);

            WorkspaceView workspace = WorkspaceView.atRoot(root);
            workspace.restore();
            CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
            ProjectSpaceView node = workspace.checkout(PROJECT, PROJECT, checkout, new ServerRef("srv"));
            ProjectSpace space = node.open();

            // A pending log that already holds the SAME element deleted twice (the shape recorded before the fix,
            // when a stale editor re-materialization showed a deleted element and it was deleted again).
            ModelElement w1 = space.project().element(W1);
            space.record(new CreateDeleteOperation(w1, true));
            space.record(new CreateDeleteOperation(w1, true));

            long deletesOfW1 = Canonization.canonize(space.pendingOperations()).stream()
                    .filter(op -> op instanceof CreateDeleteOperation cd && cd.isDelete()
                            && cd.modelElementId().equals(W1))
                    .count();
            assertEquals(1, deletesOfW1, "canonization collapses the duplicate delete to a single delete");

            CommitResult result = new CommitViewModel(PROJECT, new ControllerSyncGateway(alice, space))
                    .commit("alice", "double delete healed");
            assertTrue(result.isCommitted(),
                    "the healed batch commits instead of being rejected as 'delete of unknown element'");

            CheckoutResult after = login(baseUri, "alice").checkout(PROJECT, Branch.DEFAULT);
            assertFalse(after.project().contains(W1), "writer-1 is deleted on the server");
            node.close();
        } finally {
            server.stop();
        }
    }

    // ---- fixtures ----

    private static InMemoryProject seed() {
        InMemoryProject seed = new InMemoryProject();
        seed.addElement(ModelElement.create(LIB, "Library"));
        seed.addElement(ModelElement.create(W1, "Writer"));
        seed.addElement(ModelElement.create(W2, "Writer"));
        return seed;
    }

    private static RepositoryHttpServer startServer() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        return new RepositoryHttpServer(secured, sessions, 0).start();
    }

    private static RepositoryHttpClient login(URI baseUri, String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }
}
