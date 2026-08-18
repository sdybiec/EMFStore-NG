package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.services.AutoUpdateService;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Revert Local Changes: discards a project's uncommitted (pending) operations — structure edits and model edits
 * alike — restoring the working copy to its committed base version through {@link ProjectSpace#revert}. Destructive
 * and un-undoable, so it confirms first. Any open editor live-editing the project is re-materialized from the
 * restored state (the same reload the realtime auto-update uses, which now sees no pending edits). The Model Explorer
 * refreshes to drop reverted structure changes.
 */
public final class RevertHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        ProjectSpaceView project = BlobActions.selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Revert Local Changes", "Select a project in the Model Explorer.");
            return null;
        }
        ProjectSpace space;
        try {
            space = project.open();
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Revert Local Changes",
                    "Could not open " + project.projectId() + ".\n\n" + failed.getMessage());
            return null;
        }
        if (!space.hasPendingOperations()) {
            MessageDialog.openInformation(shell, "Revert Local Changes",
                    "There are no local changes to revert on " + project.projectId() + ".");
            return null;
        }
        boolean confirmed = MessageDialog.openConfirm(shell, "Revert Local Changes",
                "Discard all uncommitted changes to '" + project.localName() + "' and restore it to the last committed "
                        + "version?\n\nThis cannot be undone.");
        if (!confirmed) {
            return null;
        }
        try {
            space.revert();
            AutoUpdateService.get().reloadProjectEditors(project.projectId()); // rebuild open editors from base
            BlobActions.refreshNavigator(event);
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Revert Local Changes",
                    "Could not revert " + project.projectId() + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
