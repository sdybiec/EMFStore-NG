package com.humanfactor.emf.repository.clientkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Headless coverage of {@link WorkspaceView#checkout} (M4; drill-down {@code vellum-rcp-share-checkout.md} §7.3):
 * a server checkout becomes a durable, checked-out node that reopens with its content and survives a restart —
 * over the real managed store, the same recipe the SDK's {@code WorkspaceSdk.checkout} uses.
 */
class WorkspaceViewCheckoutTest {

    private static final ModelElementId WIDGET = ModelElementId.fromString("w");

    @Test
    void checkoutMaterializesADurableCheckedOutNode(@TempDir Path root) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();

        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        CheckoutResult result = new CheckoutResult(project, VersionId.of("v1"), "trunk");

        ProjectSpaceView node = model.checkout("Widgets", "Widgets", result, new ServerRef("srv"));

        assertEquals("Widgets", node.projectId());
        assertEquals(ProjectState.CHECKED_OUT, node.state());
        assertTrue(model.project("Widgets").isPresent(), "the node surfaces in the workspace");
        assertTrue(node.open().project().contains(WIDGET), "reopens from the checkpoint with the checked-out content");
    }

    @Test
    void createLocalMaterializesADurableLocalNodeThatCanBeShared(@TempDir Path root) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();

        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(WIDGET, "Widget"));

        ProjectSpaceView local = model.createLocal("Draft", "Draft", imported);
        assertEquals(ProjectState.LOCAL, local.state(), "a never-shared project is LOCAL");
        assertTrue(local.open().project().contains(WIDGET), "reopens with the onboarded content");

        // survives a restart, still LOCAL (no origin server)
        model.persist();
        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        ProjectSpaceView restored = reloaded.project("Draft").orElseThrow();
        assertEquals(ProjectState.LOCAL, restored.state());

        // it is a valid Share source: sharing it transitions the node to SHARED at v0
        ProjectSpaceView shared = reloaded.share("Draft", "Draft", restored.open().project(),
                VersionId.of("v0"), new ServerRef("srv"));
        assertEquals(ProjectState.SHARED, shared.state());
    }

    @Test
    void shareMaterializesADurableSharedNode(@TempDir Path root) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();

        InMemoryProject shared = new InMemoryProject();
        shared.addElement(ModelElement.create(WIDGET, "Widget"));

        ProjectSpaceView node = model.share("Widgets", "Widgets", shared, VersionId.of("v0"), new ServerRef("srv"));

        assertEquals(ProjectState.SHARED, node.state(), "a shared project is SHARED, not CHECKED_OUT");
        assertTrue(node.open().project().contains(WIDGET), "the shared project is checkpointed at v0");

        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        assertTrue(reloaded.project("Widgets").isPresent(), "the share is durable across a restart");
    }

    @Test
    void sharingKeepsAnOpenEditorsSpaceLiveSoLaterEditsAreCommittable(@TempDir Path root) {
        // Reproduces the "Nothing to commit" report: a model is opened in the editor, the project is shared, then the
        // user edits and commits. Share must NOT swap the project's live space out from under the open editor — if it
        // did, the editor's recorder would keep writing to a discarded space while Commit resolved a fresh, empty one,
        // so the just-made edits would be invisible ("Nothing to commit"). The promotion is in place: same node
        // identity, same ProjectSpace, only the server lineage (origin + base version) changes.
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();
        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(WIDGET, "Widget"));
        model.createLocal("gutenberg", "gutenberg", imported);

        // The editor opens the LOCAL project and holds its live space — the recorder installs on THIS instance.
        ProjectSpace editorSpace = model.project("gutenberg").orElseThrow().open();
        assertFalse(editorSpace.hasPendingOperations(), "a freshly created local project starts with nothing pending");

        // Share it while the editor is open (the order that strands edits under a replace-the-space implementation).
        ProjectSpaceView shared = model.share("gutenberg", "gutenberg", editorSpace.project(),
                VersionId.of("v0"), new ServerRef("srv"));
        assertEquals(ProjectState.SHARED, shared.state(), "the project is now SHARED at the minted root");
        assertEquals(VersionId.of("v0"), shared.handle().baseVersion(), "its base advanced to the shared root");
        assertSame(editorSpace, model.project("gutenberg").orElseThrow().open(),
                "share preserved the live project space — the open editor was not orphaned onto a new one");

        // The editor records an edit AFTER the share (as the user did: add/delete writers)...
        editorSpace.record(new AttributeOperation(WIDGET, "name", "Widget", "Gizmo"));

        // ...and Commit, resolving the node the same way the handler does, sees the pending edit.
        assertTrue(model.project("gutenberg").orElseThrow().open().hasPendingOperations(),
                "edits made in the open editor after sharing are visible to Commit, not stranded on a dead space");

        // The promotion is durable: a restart reopens the project on its server at v0 with the shared content. (A
        // restored server-origin handle reloads as CHECKED_OUT — the handle does not record the shared-vs-checked-out
        // distinction; the point here is that it is on the server, not workspace-only, and carries the shared base.)
        model.persist();
        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        ProjectSpaceView restored = reloaded.project("gutenberg").orElseThrow();
        assertTrue(restored.state().isOnServer(), "the share survived a restart — the project is on the server");
        assertEquals(VersionId.of("v0"), restored.handle().baseVersion(), "with its base at the shared root");
        assertTrue(restored.open().project().contains(WIDGET), "and reopened with the shared content");
    }

    @Test
    void baseVersionIsReadableFromTheHandleWithoutMaterializingTheProject(@TempDir Path root) {
        // The History Browser reads a checked-out project's base version on every selection (on the UI thread). It
        // must get it from the durable handle, NOT by opening the project space — opening replays the whole model's
        // snapshot, which for a large model freezes the UI. This pins that the handle carries the base version and
        // reading it does not materialize the project.
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectSpaceView node = model.checkout("Widgets", "Widgets",
                new CheckoutResult(project, VersionId.of("v7"), "trunk"), new ServerRef("srv"));

        // Reload as a fresh workspace so the node starts unopened, exactly like a project restored at launch.
        model.persist();
        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        ProjectSpaceView restored = reloaded.project("Widgets").orElseThrow();

        assertFalse(restored.isOpen(), "a restored node is not materialized up front");
        assertEquals(VersionId.of("v7"), restored.handle().baseVersion(),
                "the checked-out base version is on the handle — no open() needed to read it");
        assertFalse(restored.isOpen(), "reading the base version did not materialize the project space");
    }

    @Test
    void makeLocalDemotesAServerProjectSoItCanBeReSharedAfterAReset(@TempDir Path root) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();

        // A checked-out project whose server copy is later wiped (Reset Local Vellum) — commit/update no longer apply.
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectSpaceView checkedOut = model.checkout("Widgets", "Widgets",
                new CheckoutResult(project, VersionId.of("v7"), "trunk"), new ServerRef("srv"));
        assertEquals(ProjectState.CHECKED_OUT, checkedOut.state());

        ProjectSpaceView local = model.makeLocal(checkedOut);

        assertEquals(ProjectState.LOCAL, local.state(), "demoted to a never-shared LOCAL project");
        assertEquals(VersionId.of("0"), local.handle().baseVersion(), "server version reset to the local placeholder");
        assertTrue(local.handle().origin() == null, "the server lineage (origin) is cleared");
        assertTrue(local.open().project().contains(WIDGET), "the local content is preserved through the demotion");

        // The demotion is durable and the project is a valid Share source again (re-share to a fresh server).
        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();
        ProjectSpaceView restored = reloaded.project("Widgets").orElseThrow();
        assertEquals(ProjectState.LOCAL, restored.state(), "the demotion survived a restart");
        assertTrue(restored.open().project().contains(WIDGET), "and reopened with its content");
        ProjectSpaceView reshared = reloaded.share("Widgets", "Widgets", restored.open().project(),
                VersionId.of("v0"), new ServerRef("srv2"));
        assertEquals(ProjectState.SHARED, reshared.state(), "re-shareable onto a fresh server");
    }

    @Test
    void makeLocalOnAnAlreadyLocalProjectIsANoOp(@TempDir Path root) {
        WorkspaceView model = WorkspaceView.atRoot(root);
        model.restore();
        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectSpaceView local = model.createLocal("Draft", "Draft", imported);

        assertEquals(local, model.makeLocal(local), "an already-LOCAL project is returned unchanged");
    }

    @Test
    void aCheckoutSurvivesAWorkbenchRestart(@TempDir Path root) {
        WorkspaceView first = WorkspaceView.atRoot(root);
        first.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        first.checkout("Widgets", "Widgets", new CheckoutResult(project, VersionId.of("v1"), "trunk"),
                new ServerRef("srv"));
        first.persist();

        WorkspaceView reloaded = WorkspaceView.atRoot(root);
        reloaded.restore();

        ProjectSpaceView restored = reloaded.project("Widgets").orElseThrow();
        assertEquals(ProjectState.CHECKED_OUT, restored.state());
        assertTrue(restored.open().project().contains(WIDGET), "the checkout is durable across a restart");
    }
}
