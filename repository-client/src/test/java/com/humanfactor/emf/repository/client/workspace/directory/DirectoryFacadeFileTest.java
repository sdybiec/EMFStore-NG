package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** File attachments in the reserved structure (offline-client spec §9.5; drill-down {@code vellum-rcp-file-attachments.md}). */
class DirectoryFacadeFileTest {

    private static DirectoryFacade facade() {
        return new DirectoryFacade(new ProjectSpace("proj", new InMemoryProject()));
    }

    @Test
    void createFileAppearsAsAFileNode() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "Assets");
        ModelElementId logo = dir.createFile("Assets", "logo.png", "sha256-abc", 2048, "image/png");

        assertEquals(logo, dir.resolve("Assets/logo.png"));
        List<DirNode> children = dir.list("Assets");
        assertEquals(1, children.size());
        DirNode node = children.get(0);
        assertEquals(NodeKind.FILE, node.kind());
        assertEquals("logo.png", node.name());
        assertEquals("Assets/logo.png", node.path());
    }

    @Test
    void fileReferenceVersionsWithTheProject() {
        ProjectSpace space = new ProjectSpace("proj", new InMemoryProject());
        DirectoryFacade dir = new DirectoryFacade(space);
        dir.createFile("", "notes.txt", "sha256-one", 10, "text/plain");

        // The blob hash is a plain attribute on a File element in the project the server versions.
        assertTrue(FileNodes.reachableBlobHashes(space.project()).contains("sha256-one"));
    }

    @Test
    void replaceRepointsTheBlobHash() {
        ProjectSpace space = new ProjectSpace("proj", new InMemoryProject());
        DirectoryFacade dir = new DirectoryFacade(space);
        ModelElementId file = dir.createFile("", "notes.txt", "sha256-one", 10, "text/plain");

        dir.setBlobHash(file, "sha256-two");

        assertEquals("sha256-two", space.project().element(file).getAttribute(FileNodes.BLOB_HASH));
        assertTrue(FileNodes.reachableBlobHashes(space.project()).contains("sha256-two"));
    }

    @Test
    void filesAndFoldersCoexist() {
        DirectoryFacade dir = facade();
        dir.createFolder("", "Docs");
        dir.createModel("Docs", "Spec", null);
        dir.createFile("Docs", "diagram.svg", "sha256-x", 512, "image/svg+xml");

        List<DirNode> children = dir.list("Docs");
        assertEquals(2, children.size());
        assertTrue(children.stream().anyMatch(n -> n.kind() == NodeKind.MODEL && n.name().equals("Spec")));
        assertTrue(children.stream().anyMatch(n -> n.kind() == NodeKind.FILE && n.name().equals("diagram.svg")));
    }
}
