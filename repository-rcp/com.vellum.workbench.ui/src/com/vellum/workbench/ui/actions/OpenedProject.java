package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.session.RepositorySession;

import org.eclipse.swt.widgets.Shell;

/**
 * A project opened for a sync action: its {@link ProjectSpace} and a {@link ControllerSyncGateway} over it, with the
 * project metamodel's containment policy already installed.
 *
 * <h2>Why the three handlers share this</h2>
 * Commit, Sync and Update each opened a space and built a gateway with the same two lines, so the containment join
 * would have been the same third line three times — and the third line is the one with a trap in it.
 *
 * <p><b>{@code installContainment} goes to the server.</b> It reads the project's recorded metamodel id and fetches
 * the definition: two or three round trips. Every one of those handlers already carries a comment about keeping
 * exactly this kind of work off the display thread — "opening a project space materializes its whole model
 * snapshot", "preview() is a server round trip" — and every one of them built its gateway on the display thread,
 * because building a gateway used to be free. Adding the join there would have put a network fetch behind an
 * unresponsive UI, in the one file that already explains why not to.
 *
 * <p>So the open and the resolve happen together, inside the progress step the handler was already showing. The
 * user sees the same single "Opening …" dialog; what it covers is now the whole preparation rather than half of it.
 */
public record OpenedProject(ProjectSpace space, ControllerSyncGateway sync) {

    /**
     * Opens {@code project} and builds its gateway off the display thread, installing the metamodel's containment
     * policy so the conflict inbox also reports {@code single-container} and {@code containment-acyclic}.
     *
     * <p>Best-effort, as {@link WorkspaceActions#installContainment} is throughout: a project whose metamodel is
     * unrecorded, unpublished, or of a family that cannot answer by feature name simply gets an unpolicied gateway
     * and the containment checks stay off. Nothing about the action fails for it.
     */
    public static OpenedProject open(Shell shell, RepositorySession session, ProjectSpaceView project) {
        String projectId = project.projectId();
        return BackgroundWork.run(shell, "Opening " + projectId + "…", () -> {
            ProjectSpace space = project.open();
            return new OpenedProject(space, WorkspaceActions.installContainment(
                    session.client(), projectId, new ControllerSyncGateway(session.client(), space)));
        });
    }
}
