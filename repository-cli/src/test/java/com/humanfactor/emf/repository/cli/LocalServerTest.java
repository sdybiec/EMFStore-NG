package com.humanfactor.emf.repository.cli;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.time.Instant;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The batteries-included {@link LocalServer} (golden-paths note §Option 3): its one-line standup must yield both a
 * working in-process Workspace SDK and an authenticated HTTP client against the same secured node.
 */
class LocalServerTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private static InMemoryProject project(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static String titleOf(ProjectSpace ps) {
        return (String) ps.project().element(BOOK).getAttribute("title");
    }

    private static void edit(ProjectSpace ps, String from, String to) {
        AttributeOperation op = new AttributeOperation(BOOK, "title", from, to);
        op.apply(ps.project());
        ps.record(op);
    }

    @Test void openWorkspaceRoutesTheOfflineLoopBetweenTwoClients(@TempDir Path rootA, @TempDir Path rootB) {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            WorkspaceSdk alice = server.openWorkspace(rootA);
            alice.share(LocalServer.SERVER_ID, "proj", "a", project("A"));

            WorkspaceSdk bob = server.openWorkspace(rootB);
            assertEquals("A", titleOf(bob.checkout(LocalServer.SERVER_ID, "proj", "b")));

            edit(alice.use("a"), "A", "B");
            assertEquals(CommitResult.Status.COMMITTED, alice.commit("a", "A->B").status());

            assertEquals(UpdateResult.Status.UPDATED,
                    bob.update("b", new AbortOnHardConflictPolicy()).status());
            assertEquals("B", titleOf(bob.use("b")));

            alice.close();
            bob.close();
        }
    }

    @Test void loginYieldsAnAuthenticatedHttpClientOverTheWire() {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            assertTrue(server.port() > 0);
            assertEquals("http", server.uri().getScheme());

            RepositoryHttpClient ada = server.login("ada", "pw");
            VersionId root = ada.share("wire", project("Wire"), new LogMessage("ada", Instant.EPOCH, "share"));
            assertNotNull(root);

            // A second authenticated client sees it at head over HTTP — proves the secured node round-trips.
            RepositoryHttpClient bob = server.login("ada", "pw");
            CheckoutResult co = bob.checkout("wire", Branch.DEFAULT);
            assertEquals("Wire", (String) co.project().element(BOOK).getAttribute("title"));
        }
    }

    @Test void defaultsStartWithASeededUserAndEphemeralPort() {
        try (LocalServer server = LocalServer.inMemory().start()) {
            assertTrue(server.port() > 0);
            // No withUser(...) → the default user is seeded and login() uses it.
            RepositoryHttpClient client = server.login();
            VersionId root = client.share("d", project("D"),
                    new LogMessage(LocalServer.DEFAULT_USER, Instant.EPOCH, "share"));
            assertNotNull(root);
        }
    }
}
