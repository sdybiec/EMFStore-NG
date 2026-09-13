package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.dialogs.CommitDialog;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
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

    /** What one background round produced: the blob count to mention, and the commit's result. */
    private record Outcome(int uploaded, CommitResult result) {
    }

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Commit", "Connect to a server first.");
            return null;
        }
        ProjectSpaceView project = BlobActions.selectedProject(event);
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
        String projectId = project.projectId();
        SyncEngineService engine = SyncEngineService.get();
        String requestedMessage = null; // set once the user confirms — used to queue the commit if it fails offline

        engine.markSyncing(projectId);
        try {
            // Off the display thread: opening a project space materializes its whole model snapshot, which is the
            // costly step AutoUpdateManager also keeps off the writer loop (ProjectSpaceView.open is synchronized).
            ProjectSpace space = BackgroundWork.run(shell, "Opening " + projectId + "…", project::open);
            SyncGateway sync = new ControllerSyncGateway(session.client(), space);
            CommitViewModel commit = new CommitViewModel(projectId, sync);
            if (!commit.canCommit()) {
                MessageDialog.openInformation(shell, "Commit", "Nothing to commit on " + projectId + ".");
                return null;
            }
            CommitDialog dialog = new CommitDialog(shell, commit);
            if (dialog.open() != Window.OK) {
                return null;
            }
            final String message = dialog.message();
            requestedMessage = message;
            BlobService blobs = new BlobService(
                    new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(session.client()));
            String base = space.baseVersion().value(); // the version this commit applies onto (M10 §5 range)

            // The whole server conversation runs off the display thread. A commit does not mutate the project
            // model — the SDK's own outbox drain commits off the writer loop for exactly this reason — so unlike
            // Update's apply there is nothing here that has to be serialized with editing.
            Outcome outcome = BackgroundWork.reporting(shell, "Committing " + projectId + "…", progress -> {
                int sent = blobs.uploadPending(progress);
                return new Outcome(sent, WorkbenchSession.tracedVersioned("commit", projectId, base,
                        () -> commit.commit(author, message), r -> r.status().name(),
                        r -> r.isCommitted() ? r.newVersion().value() : null));
            });
            int uploaded = outcome.uploaded();
            CommitResult result = outcome.result();
            if (result.isCommitted()) {
                engine.clearConflicted(projectId); // a clean commit resolves any prior conflict flag
                BlobActions.refreshNavigator(event);
                String blobNote = uploaded > 0 ? " (" + uploaded + " blob(s) uploaded)" : "";
                MessageDialog.openInformation(shell, "Commit",
                        "Committed " + projectId + " at " + result.newVersion().value() + blobNote + ".");
            } else if (result.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                MessageDialog.openInformation(shell, "Commit", "Nothing to commit on " + projectId + ".");
            } else {
                MessageDialog.openWarning(shell, "Commit rejected",
                        "The branch moved on — update " + projectId + " and commit again.");
            }
        } catch (RuntimeException failed) {
            ConnectivityMonitor monitor = WorkbenchSession.connectivityMonitor();
            if (requestedMessage != null && monitor != null && monitor.isOffline()) {
                // Offline-first: don't lose the user's commit. Queue it (with their message) for the reconnect drain;
                // the durable commit token makes the eventual retry idempotent. The row badge shows Offline meanwhile.
                engine.requestPush(projectId, requestedMessage);
                MessageDialog.openInformation(shell, "Commit",
                        projectId + " is offline — your commit is queued and will sync automatically when the "
                                + "connection returns.");
            } else {
                MessageDialog.openError(shell, "Commit failed",
                        "Could not commit " + projectId + ".\n\n" + failed.getMessage());
            }
        } finally {
            engine.clearSyncing(projectId);
        }
        return null;
    }
}
