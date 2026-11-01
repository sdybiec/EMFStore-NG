package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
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
 * The Checkout Branch action (M4; drill-down {@code vellum-rcp-share-checkout.md} §7.3): like {@link CheckoutHandler}
 * but first lists the selected project's branches ({@code client.branches}) and checks the chosen one out into the
 * workspace, repointing the project's workspace node at that branch.
 */
public final class CheckoutBranchHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = Checkouts.sessionFor(event);
        if (session == null) {
            MessageDialog.openInformation(shell, "Checkout Branch", "Connect to a server first.");
            return null;
        }
        String projectId = Checkouts.selectedProjectId(event);
        if (projectId == null) {
            MessageDialog.openInformation(shell, "Checkout Branch",
                    "Select a project in the Model Repositories view.");
            return null;
        }

        List<String> branches;
        try {
            // Off the display thread: a branch listing is a server round trip, and this one runs before any dialog
            // opens, so an unreachable server froze the workbench with nothing on screen to explain why.
            branches = BackgroundWork.run(shell, "Listing branches of " + projectId + "…",
                    () -> session.client().branches(projectId));
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Checkout Branch",
                    "Could not list branches for " + projectId + ".\n\n" + failed.getMessage());
            return null;
        }
        if (branches.isEmpty()) {
            MessageDialog.openInformation(shell, "Checkout Branch", projectId + " has no branches.");
            return null;
        }

        ElementListSelectionDialog dialog = new ElementListSelectionDialog(shell, new LabelProvider());
        dialog.setTitle("Checkout Branch");
        dialog.setMessage("Select a branch of " + projectId + ":");
        dialog.setElements(branches.toArray());
        dialog.setInitialSelections(branches.contains(Branch.DEFAULT) ? Branch.DEFAULT : branches.get(0));
        if (dialog.open() != Window.OK) {
            return null;
        }
        Object chosen = dialog.getFirstResult();
        if (chosen != null) {
            Checkouts.checkout(shell, session, projectId, (String) chosen);
        }
        return null;
    }
}
