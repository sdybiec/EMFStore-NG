package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.vellum.workbench.ui.HistoryBrowserView;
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
 * Show History: brings the History Browser forward and scopes it to the selected project — a shortcut from the Model
 * Explorer to the M7 view (which otherwise scopes on workbench selection).
 */
public final class ShowHistoryHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        ProjectSpaceView project = BlobActions.selectedProject(event);
        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            IViewPart view = page.showView(HistoryBrowserView.ID);
            if (view instanceof HistoryBrowserView history && project != null) {
                history.showProject(project);
            }
        } catch (PartInitException | ExecutionException failed) {
            MessageDialog.openError(HandlerUtil.getActiveShell(event), "Show History",
                    "Could not open the History Browser.\n\n" + failed.getMessage());
        }
        return null;
    }
}
