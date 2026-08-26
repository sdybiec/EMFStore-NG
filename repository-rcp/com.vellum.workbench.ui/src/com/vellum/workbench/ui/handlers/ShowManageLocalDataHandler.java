package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.ManageLocalDataView;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Manage Local Data: brings the {@link ManageLocalDataView} forward (ADR&nbsp;0016) — the menu route to the workbench's
 * local-state screen, which is otherwise reachable only through Window ▸ Show View.
 *
 * <p>Deliberately <b>not</b> gated on a connection. The view is about what this computer keeps on disk: the checked-out
 * projects, their uncommitted edits, and the attachment cache. Those exist — and most need managing — precisely when
 * the server is unreachable, so requiring a session would withhold the screen exactly when a user reaches for it. It
 * sits on the Vellum menu's {@code admin} group rather than File, because it administers the workspace rather than
 * moving a document across a boundary (the placement rule in {@code VellumActionBarAdvisor}).
 */
public final class ShowManageLocalDataHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        try {
            IWorkbenchPage page = HandlerUtil.getActiveWorkbenchWindowChecked(event).getActivePage();
            page.showView(ManageLocalDataView.ID);
        } catch (PartInitException | ExecutionException failed) {
            MessageDialog.openError(HandlerUtil.getActiveShell(event), "Manage Local Data",
                    "Could not open the Manage Local Data view.\n\n" + failed.getMessage());
        }
        return null;
    }
}
