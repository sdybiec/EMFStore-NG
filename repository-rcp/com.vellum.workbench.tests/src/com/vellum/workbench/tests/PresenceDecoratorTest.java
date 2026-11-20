package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.providers.PresenceDecorator;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.services.PresenceService;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.eclipse.jface.viewers.DecoratingLabelProvider;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.PlatformUI;
import org.junit.Before;
import org.junit.Test;

/**
 * <b>The Model Explorer shows who else is within a project, model or folder, through a decorator a user can switch
 * off.</b>
 *
 * <p>What lies within what is {@code PresenceRollupTest}'s, in the kit, and where an editor's selection puts its user is
 * {@code EditorPresenceTest}'s. This is the decorator's own rules, and its wiring: registered and on, and applied by
 * the Model Explorer.
 */
public final class PresenceDecoratorTest {

    private static final ModelElementId MODEL = ModelElementId.fromString("model-node");

    private ProjectSpaceView onServer;
    private ProjectSpaceView local;

    @Before
    public void twoProjects() throws Exception {
        WorkspaceView workspace = WorkspaceView.atRoot(Files.createTempDirectory("presence-decorator"));
        workspace.restore();
        onServer = workspace.addProject(new ProjectSpaceHandle("p-server", "server", new ServerRef("s1"), null, null),
                ProjectState.CHECKED_OUT);
        local = workspace.addProject(new ProjectSpaceHandle("p-local", "local", null, null, null), ProjectState.LOCAL);
    }

    private static PresenceDecorator.View view(PresenceService.ProjectPresence presence, boolean unavailable) {
        return new PresenceDecorator.View() {
            @Override public PresenceService.ProjectPresence presenceIn(String projectId) {
                return "p-server".equals(projectId) ? presence : null;
            }

            @Override public boolean isUnavailable() {
                return unavailable;
            }
        };
    }

    private StructuredEntry modelRow() {
        return new StructuredEntry(onServer, new DirNode(MODEL, "Gutenberg Library", NodeKind.MODEL, "Gutenberg Library"));
    }

    @Test
    public void aProjectRowNamesWhoElseIsInItWithTheOverlay() {
        PresenceService.ProjectPresence presence =
                new PresenceService.ProjectPresence(List.of("alice", "bob"), Map.of(MODEL, List.of("alice")));

        PresenceDecorator.Decoration decoration = PresenceDecorator.decorationFor(onServer, view(presence, false));

        assertEquals("  · also here: alice, bob", decoration.suffix());
        assertTrue(decoration.overlay());
    }

    /** A model's row counts who is within it, which a peer on one of its books is. */
    @Test
    public void aModelRowNamesWhoIsWithinIt() {
        PresenceService.ProjectPresence presence =
                new PresenceService.ProjectPresence(List.of("alice", "bob"), Map.of(MODEL, List.of("alice")));

        assertEquals("  · also here: alice", PresenceDecorator.decorationFor(modelRow(), view(presence, false)).suffix());
        assertNull(PresenceDecorator.decorationFor(modelRow(),
                view(new PresenceService.ProjectPresence(List.of("bob"), Map.of()), false)));
    }

    /** "Nobody else is here" and "this server has no presence" no longer look the same. */
    @Test
    public void aServerWithoutPresenceSaysSoAndAQuietOneSaysNothing() {
        PresenceDecorator.Decoration off = PresenceDecorator.decorationFor(onServer, view(null, true));
        assertEquals("  · presence unavailable", off.suffix());
        assertFalse("nothing to point at", off.overlay());

        assertNull(PresenceDecorator.decorationFor(onServer, view(null, false)));
    }

    @Test
    public void aLocalProjectHasNoPresence() {
        assertNull(PresenceDecorator.decorationFor(local, view(null, true)));
    }

    /** Registered, on by default, and applied: the Model Explorer's labels go through Eclipse's decorators. */
    @Test
    public void theModelExplorerAppliesTheDecorator() throws Exception {
        assertTrue("the presence decorator is not registered, or not on",
                PlatformUI.getWorkbench().getDecoratorManager().getEnabled(PresenceDecorator.ID));
        Object[] provider = new Object[1];
        Display.getDefault().syncExec(() -> {
            try {
                IViewPart explorer = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage()
                        .showView("com.vellum.workbench.ui.modelExplorer");
                Field field = explorer.getClass().getDeclaredField("viewer");
                field.setAccessible(true);
                provider[0] = ((TreeViewer) field.get(explorer)).getLabelProvider();
            } catch (Exception failed) {
                throw new IllegalStateException(failed);
            }
        });
        assertTrue("the Model Explorer's labels do not go through the decorators",
                provider[0] instanceof DecoratingLabelProvider);
    }
}
