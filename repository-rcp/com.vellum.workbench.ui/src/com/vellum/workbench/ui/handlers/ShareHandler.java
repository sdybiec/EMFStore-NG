package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.dialogs.ShareDialog;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Share action (M4; drill-down {@code vellum-rcp-share-checkout.md} §4): promotes the local project selected in
 * the Model Explorer to the connected server. It sends the project's current content through {@code client.share}
 * (which mints v0 and makes the sharer the project ADMIN — what project-owner ACL, M8, builds on), then transitions
 * the workspace node to SHARED at v0 through the kit's {@link WorkspaceView#share}. Only a {@code LOCAL} project can
 * be shared; a project already on a server is left alone.
 */
public final class ShareHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Share", "Connect to a server first.");
            return null;
        }
        ProjectSpaceView node = BlobActions.selectedProject(event);
        if (node == null) {
            MessageDialog.openInformation(shell, "Share", "Select a local project in the Model Explorer.");
            return null;
        }
        if (node.state() != ProjectState.LOCAL) {
            MessageDialog.openInformation(shell, "Share",
                    node.localName() + " is already on a server — only a local project can be shared.");
            return null;
        }

        ShareDialog dialog = new ShareDialog(shell, node.localName());
        if (dialog.open() != Window.OK) {
            return null;
        }
        String projectId = dialog.projectId();
        if (projectId.isEmpty()) {
            MessageDialog.openError(shell, "Share", "A project id is required.");
            return null;
        }

        WorkspaceView workspace = WorkbenchSession.workspaceView();
        try {
            VersionId root = ShareActions.shareInteractively(shell, session, workspace, node, projectId, dialog.message());
            MessageDialog.openInformation(shell, "Share",
                    "Shared " + projectId + " to the server at " + root.value() + ".");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Share failed",
                    "Could not share " + projectId + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
