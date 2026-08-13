package com.humanfactor.emf.repository.clientkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Headless coverage of {@link WorkspaceModel#checkout} (M4; drill-down {@code vellum-rcp-share-checkout.md} §7.3):
 * a server checkout becomes a durable, checked-out node that reopens with its content and survives a restart —
 * over the real managed store, the same recipe the SDK's {@code WorkspaceSdk.checkout} uses.
 */
class WorkspaceModelCheckoutTest {

    private static final ModelElementId WIDGET = ModelElementId.fromString("w");

    @Test
    void checkoutMaterializesADurableCheckedOutNode(@TempDir Path root) {
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();

        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        CheckoutResult result = new CheckoutResult(project, VersionId.of("v1"), "trunk");

        ProjectNode node = model.checkout("Widgets", "Widgets", result, new ServerRef("srv"));

        assertEquals("Widgets", node.projectId());
        assertEquals(ProjectState.CHECKED_OUT, node.state());
        assertTrue(model.project("Widgets").isPresent(), "the node surfaces in the workspace");
        assertTrue(node.open().project().contains(WIDGET), "reopens from the checkpoint with the checked-out content");
    }

    @Test
    void createLocalMaterializesADurableLocalNodeThatCanBeShared(@TempDir Path root) {
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();

        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(WIDGET, "Widget"));

        ProjectNode local = model.createLocal("Draft", "Draft", imported);
        assertEquals(ProjectState.LOCAL, local.state(), "a never-shared project is LOCAL");
        assertTrue(local.open().project().contains(WIDGET), "reopens with the onboarded content");

        // survives a restart, still LOCAL (no origin server)
        model.persist();
        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();
        ProjectNode restored = reloaded.project("Draft").orElseThrow();
        assertEquals(ProjectState.LOCAL, restored.state());

        // it is a valid Share source: sharing it transitions the node to SHARED at v0
        ProjectNode shared = reloaded.share("Draft", "Draft", restored.open().project(),
                VersionId.of("v0"), new ServerRef("srv"));
        assertEquals(ProjectState.SHARED, shared.state());
    }

    @Test
    void shareMaterializesADurableSharedNode(@TempDir Path root) {
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();

        InMemoryProject shared = new InMemoryProject();
        shared.addElement(ModelElement.create(WIDGET, "Widget"));

        ProjectNode node = model.share("Widgets", "Widgets", shared, VersionId.of("v0"), new ServerRef("srv"));

        assertEquals(ProjectState.SHARED, node.state(), "a shared project is SHARED, not CHECKED_OUT");
        assertTrue(node.open().project().contains(WIDGET), "the shared project is checkpointed at v0");

        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();
        assertTrue(reloaded.project("Widgets").isPresent(), "the share is durable across a restart");
    }

    @Test
    void baseVersionIsReadableFromTheHandleWithoutMaterializingTheProject(@TempDir Path root) {
        // The History Browser reads a checked-out project's base version on every selection (on the UI thread). It
        // must get it from the durable handle, NOT by opening the project space — opening replays the whole model's
        // snapshot, which for a large model freezes the UI. This pins that the handle carries the base version and
        // reading it does not materialize the project.
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectNode node = model.checkout("Widgets", "Widgets",
                new CheckoutResult(project, VersionId.of("v7"), "trunk"), new ServerRef("srv"));

        // Reload as a fresh workspace so the node starts unopened, exactly like a project restored at launch.
        model.persist();
        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();
        ProjectNode restored = reloaded.project("Widgets").orElseThrow();

        assertFalse(restored.isOpen(), "a restored node is not materialized up front");
        assertEquals(VersionId.of("v7"), restored.handle().baseVersion(),
                "the checked-out base version is on the handle — no open() needed to read it");
        assertFalse(restored.isOpen(), "reading the base version did not materialize the project space");
    }

    @Test
    void makeLocalDemotesAServerProjectSoItCanBeReSharedAfterAReset(@TempDir Path root) {
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();

        // A checked-out project whose server copy is later wiped (Reset Local Vellum) — commit/update no longer apply.
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectNode checkedOut = model.checkout("Widgets", "Widgets",
                new CheckoutResult(project, VersionId.of("v7"), "trunk"), new ServerRef("srv"));
        assertEquals(ProjectState.CHECKED_OUT, checkedOut.state());

        ProjectNode local = model.makeLocal(checkedOut);

        assertEquals(ProjectState.LOCAL, local.state(), "demoted to a never-shared LOCAL project");
        assertEquals(VersionId.of("0"), local.handle().baseVersion(), "server version reset to the local placeholder");
        assertTrue(local.handle().origin() == null, "the server lineage (origin) is cleared");
        assertTrue(local.open().project().contains(WIDGET), "the local content is preserved through the demotion");

        // The demotion is durable and the project is a valid Share source again (re-share to a fresh server).
        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();
        ProjectNode restored = reloaded.project("Widgets").orElseThrow();
        assertEquals(ProjectState.LOCAL, restored.state(), "the demotion survived a restart");
        assertTrue(restored.open().project().contains(WIDGET), "and reopened with its content");
        ProjectNode reshared = reloaded.share("Widgets", "Widgets", restored.open().project(),
                VersionId.of("v0"), new ServerRef("srv2"));
        assertEquals(ProjectState.SHARED, reshared.state(), "re-shareable onto a fresh server");
    }

    @Test
    void makeLocalOnAnAlreadyLocalProjectIsANoOp(@TempDir Path root) {
        WorkspaceModel model = WorkspaceModel.atRoot(root);
        model.restore();
        InMemoryProject imported = new InMemoryProject();
        imported.addElement(ModelElement.create(WIDGET, "Widget"));
        ProjectNode local = model.createLocal("Draft", "Draft", imported);

        assertEquals(local, model.makeLocal(local), "an already-LOCAL project is returned unchanged");
    }

    @Test
    void aCheckoutSurvivesAWorkbenchRestart(@TempDir Path root) {
        WorkspaceModel first = WorkspaceModel.atRoot(root);
        first.restore();
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(WIDGET, "Widget"));
        first.checkout("Widgets", "Widgets", new CheckoutResult(project, VersionId.of("v1"), "trunk"),
                new ServerRef("srv"));
        first.persist();

        WorkspaceModel reloaded = WorkspaceModel.atRoot(root);
        reloaded.restore();

        ProjectNode restored = reloaded.project("Widgets").orElseThrow();
        assertEquals(ProjectState.CHECKED_OUT, restored.state());
        assertTrue(restored.open().project().contains(WIDGET), "the checkout is durable across a restart");
    }
}
