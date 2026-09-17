package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.MergePreview;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.WorkspaceCli;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** §8 follow-on: the conflict surface wired through the SDK and CLI between two clients. */
class ConflictSurfaceSdkTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book-1");

    private final Map<String, RepositoryService> servers = new HashMap<>();
    private final ConnectionProvider provider =
            (server, session) -> InProcessServerConnection.of(servers.get(server.id()));

    private static InMemoryProject book(String title) {
        InMemoryProject p = new InMemoryProject();
        InMemoryModelElement e = new InMemoryModelElement(BOOK, "Book");
        e.setAttribute("title", title);
        p.addElement(e);
        return p;
    }

    private static void retitle(ProjectSpace ps, String from, String to) {
        AttributeOperation op = new AttributeOperation(BOOK, "title", from, to);
        op.apply(ps.project());
        ps.record(op);
    }

    private static String titleOf(ProjectSpace ps) {
        return (String) ps.project().element(BOOK).getAttribute("title");
    }

    @Test void conflictsAndPreviewSurfaceAConcurrentEdit(@TempDir Path rootA, @TempDir Path rootB) {
        servers.put("s1", new RepositoryService(new InMemoryPersistenceProvider()));

        WorkspaceSdk alice = WorkspaceSdk.open(rootA, provider);
        alice.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        alice.share("s1", "proj", "a", book("Grimm"));

        WorkspaceSdk bob = WorkspaceSdk.open(rootB, provider);
        bob.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        ProjectSpace bps = bob.checkout("s1", "proj", "b");

        // Alice edits and commits; Bob edits the same attribute locally
        retitle(alice.use("a"), "Grimm", "A");
        alice.commit("a", "A");
        retitle(bps, "Grimm", "B");

        // the inbox surfaces exactly one hard decision
        ConflictInbox inbox = bob.conflicts("b");
        assertEquals(1, inbox.decisions().size());

        // preview mutates nothing — Bob's local edit still stands
        MergePreview preview = bob.previewUpdate("b", new PreferLocalPolicy());
        assertEquals(1, preview.decisions().size());
        assertEquals("B", titleOf(bps), "preview must not apply the merge");
        alice.close();
        bob.close();
        bps.close();
    }

    @Test void cliSurfacesConflictsAndPreview(@TempDir Path rootA, @TempDir Path rootB) {
        servers.put("s1", new RepositoryService(new InMemoryPersistenceProvider()));

        WorkspaceSdk alice = WorkspaceSdk.open(rootA, provider);
        alice.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        alice.share("s1", "proj", "a", book("Grimm"));

        WorkspaceSdk bob = WorkspaceSdk.open(rootB, provider);
        bob.addServer("s1", "h", 1, Protocol.IN_PROCESS, "");
        ProjectSpace bps = bob.checkout("s1", "proj", "b");  // check out at v0, before Alice commits

        retitle(alice.use("a"), "Grimm", "A");
        alice.commit("a", "A");
        retitle(bps, "Grimm", "B");

        WorkspaceCli cli = new WorkspaceCli(bob);
        assertTrue(cli.execute("conflicts b").startsWith("1 conflict(s)"));
        assertTrue(cli.execute("update b --preview").contains("no changes made"));
        assertEquals("B", titleOf(bps), "preview leaves the workspace untouched");
        alice.close();
        bob.close();
        bps.close();
    }
}
