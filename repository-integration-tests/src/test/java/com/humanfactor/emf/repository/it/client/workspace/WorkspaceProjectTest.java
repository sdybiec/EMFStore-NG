package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.PushConflictException;
import com.humanfactor.emf.repository.client.workspace.WorkspaceProject;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The task-shaped {@link WorkspaceProject} handle (design note golden-paths §Option&nbsp;1), asserted over the same
 * in-process substrate as {@link WorkspaceSdkTest}: it must route edit → push → converge exactly as the raw façade
 * verbs do, and its {@code push} commit-with-rebase loop must land two divergent librarians on one head.
 */
class WorkspaceProjectTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private final Map<String, RepositoryService> servers = new HashMap<>();
    private final ConnectionProvider provider =
            (server, session) -> InProcessServerConnection.of(servers.get(server.id()));

    private void newServer(String id) {
        servers.put(id, new RepositoryService(new InMemoryPersistenceProvider()));
    }

    private static InMemoryProject project(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement book = new InMemoryModelElement(BOOK, "Book");
        book.setAttribute("title", title);
        p.addElement(book);
        return p;
    }

    private static String titleOf(Project p) {
        return (String) p.element(BOOK).getAttribute("title");
    }

    /** Edit through the low-level record path (the handle's {@code edit()} recorder is unit-tested elsewhere). */
    private static void retitle(WorkspaceProject p, String from, String to) {
        AttributeOperation op = new AttributeOperation(BOOK, "title", from, to);
        op.apply(p.model());
        p.space().record(op);
    }

    @Test void handleExposesIdentityAndStateOfItsSpace(@TempDir Path root) {
        newServer("s1");
        WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
        sdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject p = sdk.shareProject("s1", "proj", "a", project("A"));

        assertEquals("a", p.name());
        assertEquals("A", titleOf(p.model()));
        assertNotNull(p.baseVersion());
        assertFalse(p.dirty());

        retitle(p, "A", "B");
        assertTrue(p.dirty());
        sdk.close();
    }

    @Test void pushConvergesTwoDivergentLibrarians(@TempDir Path rootA, @TempDir Path rootB) {
        newServer("s1");

        WorkspaceSdk aliceSdk = WorkspaceSdk.open(rootA, provider);
        aliceSdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject alice = aliceSdk.shareProject("s1", "proj", "a", project("A"));  // v0 on the server

        WorkspaceSdk bobSdk = WorkspaceSdk.open(rootB, provider);
        bobSdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject bob = bobSdk.checkoutProject("s1", "proj", "b");
        assertEquals("A", titleOf(bob.model()));

        // Both edit offline; Alice pushes first and moves the head.
        retitle(alice, "A", "Alice");
        retitle(bob, "A", "Bob");
        VersionId aliceHead = alice.push("alice retitles");
        assertNotNull(aliceHead);
        assertFalse(alice.dirty());

        // Bob's push is rejected against Alice's moved head, rebases under PreferLocal, and re-commits — one call.
        VersionId bobHead = bob.push("bob retitles", new PreferLocalPolicy());
        assertNotNull(bobHead);
        assertFalse(bob.dirty());
        assertEquals("Bob", titleOf(bob.model()));   // PreferLocal kept Bob's edit through the rebase

        // Alice pulls forward and converges to the one head.
        assertEquals(UpdateResult.Status.UPDATED, alice.update().status());
        assertEquals("Bob", titleOf(alice.model()));
        assertEquals(bob.baseVersion(), alice.baseVersion());
        aliceSdk.close();
        bobSdk.close();
    }

    @Test void pushOnNothingPendingReturnsBaseVersion(@TempDir Path root) {
        newServer("s1");
        WorkspaceSdk sdk = WorkspaceSdk.open(root, provider);
        sdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject p = sdk.shareProject("s1", "proj", "a", project("A"));

        assertEquals(p.baseVersion(), p.push("nothing to commit"));
        sdk.close();
    }

    @Test void pushThrowsPushConflictUnderTheAbortingDefault(@TempDir Path rootA, @TempDir Path rootB) {
        newServer("s1");

        WorkspaceSdk aliceSdk = WorkspaceSdk.open(rootA, provider);
        aliceSdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject alice = aliceSdk.shareProject("s1", "proj", "a", project("A"));

        WorkspaceSdk bobSdk = WorkspaceSdk.open(rootB, provider);
        bobSdk.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        WorkspaceProject bob = bobSdk.checkoutProject("s1", "proj", "b");

        // A genuine collision: same element + feature edited on both sides.
        retitle(alice, "A", "Alice");
        retitle(bob, "A", "Bob");
        alice.push("alice retitles");

        // Bob's default push uses AbortOnHardConflictPolicy → the rebase aborts, and push surfaces the inbox.
        PushConflictException ex = assertThrows(PushConflictException.class, () -> bob.push("bob retitles"));
        assertNotNull(ex.inbox());
        assertTrue(bob.dirty());   // aborted: Bob's pending is untouched, ready for an explicit resolve
        aliceSdk.close();
        bobSdk.close();
    }
}
