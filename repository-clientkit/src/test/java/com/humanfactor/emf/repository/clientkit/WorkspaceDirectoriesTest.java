package com.humanfactor.emf.repository.clientkit;

import com.humanfactor.emf.repository.model.InMemoryProject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of the workspace-directory tree {@link WorkspaceView} adds — create/rename/move/delete directories,
 * placing and moving projects between them, and persistence across a restart (over a real filesystem store).
 */
class WorkspaceDirectoriesTest {

    private static WorkspaceView restored(Path root) {
        WorkspaceView ws = WorkspaceView.atRoot(root);
        ws.restore();
        return ws;
    }

    private static ProjectSpaceView local(WorkspaceView ws, String name, String dir) {
        return ws.createLocal("id-" + name, name, new InMemoryProject(), dir);
    }

    @Test
    void createDirectoryAutoCreatesAncestorsAndListsChildren(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ws.createDirectory("libraries/rare");

        assertTrue(ws.directoryExists("libraries"), "ancestor auto-created");
        assertTrue(ws.directoryExists("libraries/rare"));
        assertEquals(List.of("libraries"), ws.childDirectories(""));
        assertEquals(List.of("libraries/rare"), ws.childDirectories("libraries"));
    }

    @Test
    void createLocalPlacesTheProjectAndItSurvivesARestart(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        local(ws, "Gutenberg", "libraries");

        assertEquals("libraries", ws.project("Gutenberg").orElseThrow().directoryPath());
        assertEquals(List.of("Gutenberg"), names(ws.projectsIn("libraries")));
        assertTrue(ws.projectsIn("").isEmpty(), "not at the root");

        WorkspaceView reopened = restored(root);
        assertEquals("libraries", reopened.project("Gutenberg").orElseThrow().directoryPath(),
                "the placement persists across a restart");
        assertTrue(reopened.directoryExists("libraries"));
    }

    @Test
    void emptyDirectoryPersistsAcrossARestart(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ws.createDirectory("scratch");

        WorkspaceView reopened = restored(root);
        assertTrue(reopened.directoryExists("scratch"), "an empty directory survives without any project in it");
    }

    @Test
    void moveProjectBetweenDirectoriesAndToRoot(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ProjectSpaceView p = local(ws, "Gutenberg", "");
        List<WorkspaceEvent> events = new ArrayList<>();
        ws.addListener(events::add);

        ProjectSpaceView moved = ws.moveProject(p, "libraries/public");
        assertEquals("libraries/public", moved.directoryPath());
        assertEquals(List.of("Gutenberg"), names(ws.projectsIn("libraries/public")));
        assertTrue(ws.directoryExists("libraries/public"), "the destination was auto-created");
        assertEquals(WorkspaceEvent.Kind.DIRECTORIES_CHANGED, events.get(events.size() - 1).kind());

        ProjectSpaceView backToRoot = ws.moveProject(moved, "");
        assertEquals("", backToRoot.directoryPath());
        assertEquals(List.of("Gutenberg"), names(ws.projectsIn("")));
    }

    @Test
    void renameDirectoryReparentsDescendantFoldersAndProjects(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ws.createDirectory("libs/rare");
        local(ws, "Gutenberg", "libs/rare");

        ws.renameDirectory("libs", "libraries");

        assertFalse(ws.directoryExists("libs"));
        assertTrue(ws.directoryExists("libraries"));
        assertTrue(ws.directoryExists("libraries/rare"), "the descendant folder is re-parented");
        assertEquals("libraries/rare", ws.project("Gutenberg").orElseThrow().directoryPath(),
                "the contained project is re-parented");
    }

    @Test
    void moveDirectoryRejectsMovingIntoItselfAndReparentsOtherwise(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ws.createDirectory("a/b");
        ws.createDirectory("target");
        local(ws, "Model", "a/b");

        assertThrows(IllegalArgumentException.class, () -> ws.moveDirectory("a", "a/b"),
                "cannot move a directory into its own subtree");

        ws.moveDirectory("a", "target");
        assertTrue(ws.directoryExists("target/a/b"));
        assertEquals("target/a/b", ws.project("Model").orElseThrow().directoryPath());
        assertFalse(ws.directoryExists("a"));
    }

    @Test
    void deleteDirectoryRequiresEmptyUnlessRecursiveWhichPreservesModels(@TempDir Path root) {
        WorkspaceView ws = restored(root);
        ws.createDirectory("libraries");
        local(ws, "Gutenberg", "libraries");

        assertThrows(IllegalStateException.class, () -> ws.deleteDirectory("libraries", false),
                "a non-empty directory is not deleted without recursive");

        ws.deleteDirectory("libraries", true);
        assertFalse(ws.directoryExists("libraries"), "the folder is gone");
        assertTrue(ws.project("Gutenberg").isPresent(), "the model is preserved");
        assertEquals("", ws.project("Gutenberg").orElseThrow().directoryPath(), "re-rooted to the parent");
    }

    private static List<String> names(List<ProjectSpaceView> nodes) {
        return nodes.stream().map(ProjectSpaceView::localName).toList();
    }
}
