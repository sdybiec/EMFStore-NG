package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.CollaboratorsView;
import com.vellum.workbench.ui.providers.PresenceDecorator;
import com.vellum.workbench.ui.services.Collaborators;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.eclipse.ui.PlatformUI;
import org.junit.Assume;
import org.junit.Test;

/**
 * <b>A peer simulated through {@code PresenceService.simulate} reaches everything the workbench shows about
 * presence, and leaves it when the simulation closes.</b>
 *
 * <p>This is the glue earlier entries recorded as untested: {@code PresenceService}'s refresh building the
 * decorator's snapshot and the Collaborators rows from what the manager reports. The pieces either side were tested
 * from hand-built rows and presences; with the seam, the real refresh runs between them.
 */
public class ASimulatedPeerReachesEveryPresenceSurfaceTest extends WorkbenchBotTest {

    @Test
    public void aSimulatedPeerIsShownEverywhereAndThenNowhere() throws Exception {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());
        String projectId = "simulated-presence-" + System.nanoTime();
        // A project on a server: presence is only ever shown for one. Never opened, so nothing is fetched.
        ProjectSpaceView project = workspace.addProject(
                new ProjectSpaceHandle(projectId, projectId, new ServerRef("s1"), null,
                        java.nio.file.Files.createTempDirectory("simulated-presence").toString()),
                ProjectState.CHECKED_OUT);
        PresenceService service = PresenceService.get();
        onUiThread((org.eclipse.swtbot.swt.finder.results.VoidResult) () -> {
            try {
                PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().showView(CollaboratorsView.ID);
            } catch (Exception failed) {
                throw new IllegalStateException(failed);
            }
        });
        try (AutoCloseable alice = service.simulate(projectId, List.of(new Presence("alice", null, Instant.now())))) {
            waitFor("the decorator's snapshot never saw the simulated peer",
                    () -> service.presenceIn(projectId) != null);
            assertEquals(List.of("alice"), service.presenceIn(projectId).peers());
            assertEquals("  · also here: alice", PresenceDecorator.decorationFor(project, service).suffix());

            Collaborators.InProject row = service.collaborators().stream()
                    .filter(candidate -> candidate.projectId().equals(projectId)).findFirst().orElseThrow();
            assertEquals(1, row.people().size());
            assertEquals("alice", row.people().get(0).username());
            assertEquals("in the project", row.people().get(0).where());
            waitFor("the Collaborators view never drew the simulated peer", () -> collaboratorsViewShows(projectId));
        } finally {
            waitFor("the simulated peer outlived its simulation", () -> service.presenceIn(projectId) == null);
            assertNull("nothing left in the decorations", PresenceDecorator.decorationFor(project, service));
            waitFor("the Collaborators view still shows a peer whose simulation closed",
                    () -> !collaboratorsViewShows(projectId));
            workspace.remove(project);
        }
    }

    private boolean collaboratorsViewShows(String projectId) {
        return onUiThread((org.eclipse.swtbot.swt.finder.results.BoolResult) () -> {
            org.eclipse.swt.widgets.Tree tree = (org.eclipse.swt.widgets.Tree) ((org.eclipse.jface.viewers.TreeViewer)
                    viewerOf()).getControl();
            for (org.eclipse.swt.widgets.TreeItem item : tree.getItems()) {
                if (item.getText().startsWith(projectId + "  (")) {
                    return true;
                }
            }
            return false;
        });
    }

    private static Object viewerOf() {
        CollaboratorsView view = (CollaboratorsView) PlatformUI.getWorkbench().getActiveWorkbenchWindow()
                .getActivePage().findView(CollaboratorsView.ID);
        return view.getSite().getSelectionProvider();
    }

    private static void waitFor(String failure, Supplier<Boolean> condition) {
        bot.waitUntil(new DefaultCondition() {
            @Override
            public boolean test() {
                return condition.get();
            }

            @Override
            public String getFailureMessage() {
                return failure;
            }
        });
    }
}
