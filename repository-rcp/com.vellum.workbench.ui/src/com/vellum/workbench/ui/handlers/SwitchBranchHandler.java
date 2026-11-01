package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.dialogs.ElementListSelectionDialog;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Switch Branch: lists the branches of the selected (shared/checked-out) project and checks the chosen one out into
 * the workspace — the Model Explorer counterpart of the Model Repositories' Checkout Branch. One workspace node per
 * project, so a branch checkout repoints it (via {@link Checkouts#checkout}). A LOCAL project has no server branches.
 */
public final class SwitchBranchHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Switch Branch", "Connect to a server first.");
            return null;
        }
        ProjectSpaceView node = BlobActions.selectedProject(event);
        if (node == null) {
            MessageDialog.openInformation(shell, "Switch Branch", "Select a project in the Model Explorer.");
            return null;
        }
        if (node.state() == ProjectState.LOCAL) {
            MessageDialog.openInformation(shell, "Switch Branch",
                    node.localName() + " is a local project — share it first to work with server branches.");
            return null;
        }
        String projectId = node.projectId();

        List<String> branches;
        try {
            // Off the display thread: a branch listing is a server round trip, and this one runs before any dialog
            // opens, so an unreachable server froze the workbench with nothing on screen to explain why.
            branches = BackgroundWork.run(shell, "Listing branches of " + projectId + "…",
                    () -> session.client().branches(projectId));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Switch Branch",
                    "Could not list branches for " + projectId + ".\n\n" + failed.getMessage());
            return null;
        }
        if (branches.isEmpty()) {
            MessageDialog.openInformation(shell, "Switch Branch", projectId + " has no branches.");
            return null;
        }

        ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
        dialog.setTitle("Switch Branch");
        dialog.setMessage("Check out a branch of " + projectId + ":");
        dialog.setElements(branches.toArray());
        dialog.setInitialSelections(branches.contains(Branch.DEFAULT) ? Branch.DEFAULT : branches.get(0));
        if (dialog.open() != Window.OK || dialog.getFirstResult() == null) {
            return null;
        }
        Checkouts.checkout(shell, session, projectId, (String) dialog.getFirstResult());
        return null;
    }
}
