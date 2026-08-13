package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Commit action (M5; drill-down {@code vellum-rcp-commit-update-dialogs.md}): opens the {@link CommitDialog} for
 * the selected checked-out project, then — on confirm — uploads any pending attachment blobs and commits the pending
 * change set through {@link CommitViewModel#commit}. A rejected commit (the branch moved on) tells the user to update
 * first; a clean commit reports the new version.
 */
public final class CommitHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Commit", "Connect to a server first.");
            return null;
        }
        ProjectNode project = BlobActions.selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Commit", "Select a checked-out project.");
            return null;
        }
        // A local project has never been shared, so it exists on no server: committing it would send the change set
        // to the connected server (where it does not exist) and fail with a raw "access denied … may not WRITE". The
        // command enablement already gates this (onServerProjectSelected); this guards the direct-invocation path too.
        if (!project.state().isOnServer()) {
            MessageDialog.openInformation(shell, "Commit",
                    project.projectId() + " is a local project. Share it to a server before you can commit.");
            return null;
        }
        String author = session.connection().session().map(UserSession::username).orElse("");

        try {
            ProjectSpace space = project.open();
            SyncGateway sync = new ControllerSyncGateway(session.client(), space);
            CommitViewModel commit = new CommitViewModel(project.projectId(), sync);
            if (!commit.canCommit()) {
                MessageDialog.openInformation(shell, "Commit", "Nothing to commit on " + project.projectId() + ".");
                return null;
            }
            CommitDialog dialog = new CommitDialog(shell, commit);
            if (dialog.open() != Window.OK) {
                return null;
            }
            BlobService blobs = new BlobService(
                    new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(session.client()));
            int uploaded = blobs.uploadPending();
            String base = space.baseVersion().value(); // the version this commit applies onto (M10 §5 range)
            CommitResult result = WorkbenchSession.tracedVersioned("commit", project.projectId(), base,
                    () -> commit.commit(author, dialog.message()), r -> r.status().name(),
                    r -> r.isCommitted() ? r.newVersion().value() : null);
            if (result.isCommitted()) {
                BlobActions.refreshNavigator(event);
                String blobNote = uploaded > 0 ? " (" + uploaded + " blob(s) uploaded)" : "";
                MessageDialog.openInformation(shell, "Commit",
                        "Committed " + project.projectId() + " at " + result.newVersion().value() + blobNote + ".");
            } else if (result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                MessageDialog.openInformation(shell, "Commit", "Nothing to commit on " + project.projectId() + ".");
            } else {
                MessageDialog.openWarning(shell, "Commit rejected",
                        "The branch moved on — update " + project.projectId() + " and commit again.");
            }
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Commit failed",
                    "Could not commit " + project.projectId() + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
