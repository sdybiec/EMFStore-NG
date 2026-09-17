package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** P3 (spec §16): the workspace wires a SynchronizationController per handle and routes sync. */
class WorkspaceSdkTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private final Map<String, RepositoryService> servers = new HashMap<>();
    private final ConnectionProvider provider =
            (server, session) -> InProcessServerConnection.of(servers.get(server.id()));

    private RepositoryService newServer(String id) {
        RepositoryService s = new RepositoryService(new InMemoryPersistenceProvider());
        servers.put(id, s);
        return s;
    }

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
        op.apply(ps.project());   // mutate the live model
        ps.record(op);            // add to pending + durable log
    }

    @Test void twoProjectSpacesFromTwoServers(@TempDir Path root) {
        newServer("s1");
        newServer("s2");
        WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
        sdk.addServer("s1", "h1", 1, Protocol.IN_PROCESS, "");
        sdk.addServer("s2", "h2", 2, Protocol.IN_PROCESS, "");

        sdk.share("s1", "projA", "a", project("A"));
        sdk.share("s2", "projB", "b", project("B"));

        assertEquals(2, sdk.list().size());
        assertEquals("A", titleOf(sdk.use("a")));
        assertEquals("B", titleOf(sdk.use("b")));
        sdk.close();
    }

    @Test void commitUpdateSyncAreRoutedBetweenClients(@TempDir Path rootA, @TempDir Path rootB) {
        newServer("s1");

        WorkspaceSdk alice = WorkspaceSdk.open(rootA, provider);
        alice.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        alice.share("s1", "proj", "a", project("A"));      // v0 on the server

        WorkspaceSdk bob = WorkspaceSdk.open(rootB, provider);
        bob.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        assertEquals("A", titleOf(bob.checkout("s1", "proj", "b")));

        // Alice edits and commits
        edit(alice.use("a"), "A", "B");
        assertEquals(CommitResult.Status.COMMITTED, alice.commit("a", "A->B").status());

        // Bob updates and sees Alice's change (routed through the server)
        assertEquals(UpdateResult.Status.UPDATED, bob.update("b", new AbortOnHardConflictPolicy()).status());
        assertEquals("B", titleOf(bob.use("b")));

        // Bob edits and syncs (locked update + commit)
        edit(bob.use("b"), "B", "C");
        assertEquals(SyncResult.Status.SYNCED, bob.sync("b", "B->C").status());

        // Alice updates and sees Bob's change
        assertEquals(UpdateResult.Status.UPDATED, alice.update("a", new AbortOnHardConflictPolicy()).status());
        assertEquals("C", titleOf(alice.use("a")));
        alice.close();
        bob.close();
    }

    @Test void reopenRestoresHandlesAndOpensOffline(@TempDir Path root) {
        newServer("s1");
        WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
        sdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        sdk.share("s1", "proj", "a", project("A"));
        edit(sdk.use("a"), "A", "B");
        sdk.commit("a", "A->B");

        // a fresh SDK over the same root restores the registry and opens the space offline
        sdk.close(); // a restart means the first session is gone; leaving it open puts two handles on one
                     // pending.log, which is legal on Linux and refuses the next rename on Windows
        WorkspaceSdk reopened = WorkspaceSdk.open(root, provider);
        assertEquals(1, reopened.list().size());
        assertEquals("proj", reopened.list().get(0).projectId());
        assertEquals("B", titleOf(reopened.use("a")));
        reopened.close();
    }
}
