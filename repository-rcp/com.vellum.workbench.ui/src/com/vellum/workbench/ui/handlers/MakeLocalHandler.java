package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Make Local action (drill-down {@code vellum-rcp-local-server-and-acl.md}, recovery path): detaches a shared or
 * checked-out project from its server, demoting it back to a workspace-only {@link ProjectState#LOCAL} project through
 * the kit's {@link WorkspaceView#makeLocal}. It is the recovery path for when the project's server copy is gone — a
 * Reset Local Vellum wiped the local server, or the origin server was decommissioned — so commit and update can no
 * longer reach it. The local content (the materialized snapshot and any uncommitted edits) is kept; only the server
 * lineage is cleared, so the project can be {@linkplain ShareHandler shared} to a fresh server.
 *
 * <p>The inverse of {@link ShareHandler}, and gated the same way: enabled for any workspace project row but a no-op
 * (with a note) on a project that is already local. No server connection is required — the demotion is entirely local.
 */
public final class MakeLocalHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        ProjectSpaceView node = BlobActions.selectedProject(event);
        if (node == null) {
            MessageDialog.openInformation(shell, "Make Local", "Select a project in the Model Explorer.");
            return null;
        }
        if (node.state() == ProjectState.LOCAL) {
            MessageDialog.openInformation(shell, "Make Local",
                    node.localName() + " is already a local project — it is not connected to a server.");
            return null;
        }
        boolean confirmed = MessageDialog.openConfirm(shell, "Make Local",
                "Detach " + node.localName() + " from its server and make it a local project?\n\n"
                        + "Its content and any uncommitted changes are kept, but its link to the server is cleared — "
                        + "you will need to Share it again to put it back on a server. Use this to recover a project "
                        + "whose server is gone (for example, after Reset Local Vellum).");
        if (!confirmed) {
            return null;
        }
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        try {
            workspace.makeLocal(node);
            MessageDialog.openInformation(shell, "Make Local",
                    node.localName() + " is now a local project. Share it to put it on a server.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Make Local failed",
                    "Could not make " + node.localName() + " local.\n\n" + failed.getMessage());
        }
        return null;
    }
}
