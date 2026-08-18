package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.PermissionsView;
import com.vellum.workbench.ui.actions.BlobActions;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Permissions…: brings the Permissions view forward and scopes it to the selected project — a shortcut from the Model
 * Explorer to the M8 project-ACL view (which otherwise scopes on workbench selection).
 */
public final class ShowPermissionsHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        ProjectSpaceView project = BlobActions.selectedProject(event);
        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            IViewPart view = page.showView(PermissionsView.ID);
            if (view instanceof PermissionsView permissions && project != null) {
                permissions.showProject(project);
            }
        } catch (PartInitException | ExecutionException failed) {
            MessageDialog.openError(HandlerUtil.getActiveShell(event), "Permissions",
                    "Could not open the Permissions view.\n\n" + failed.getMessage());
        }
        return null;
    }
}
