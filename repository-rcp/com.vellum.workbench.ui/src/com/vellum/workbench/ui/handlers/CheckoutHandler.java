package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.ui.actions.Checkouts;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Checkout action (M4; drill-down {@code vellum-rcp-share-checkout.md} §7.3): checks the project selected in the
 * Model Repositories view out at the default branch into the local workspace, so it appears in the Model Explorer
 * and the commit/update/attach/edit flows have something to act on. Delegates the durable checkout to the kit
 * ({@link WorkspaceModel#checkout} via {@link Checkouts}).
 */
public final class CheckoutHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Checkout", "Connect to a server first.");
            return null;
        }
        String projectId = Checkouts.selectedProjectId(event);
        if (projectId == null) {
            MessageDialog.openInformation(shell, "Checkout", "Select a project in the Model Repositories view.");
            return null;
        }
        Checkouts.checkout(shell, session, projectId, Branch.DEFAULT);
        return null;
    }
}
