package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.services.PresenceHints;
import com.vellum.workbench.ui.services.PresenceService;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.actions.OpenedProject;
import com.vellum.rcp.ui.dialogs.CommitDialog;
import com.vellum.workbench.ui.preferences.PreferredChangeTreeSettings;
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
            OpenedProject opened = OpenedProject.open(shell, session, project);
            ProjectSpace space = opened.space();
            SyncGateway sync = opened.sync();
            CommitViewModel commit = new CommitViewModel(projectId, sync);
            if (!commit.canCommit()) {
                MessageDialog.openInformation(shell, "Commit", "Nothing to commit on " + projectId + ".");
                return null;
            }
            CommitDialog dialog = new CommitDialog(shell, commit, "Commit Changes", new PreferredChangeTreeSettings(),
                    PresenceService.get().hintFor(project, commit.preview().operations(),
                            PresenceHints.Direction.OUTGOING));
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
            //
            // Two rounds, not one, and the seam between them is where stopping stops being free. The uploads
            // walk a set and can be abandoned between any two of them, so that round's dialog offers Stop
            // waiting. The commit is one round trip whose answer may be lost in flight — the ack-lost case the
            // idempotent commit token exists to survive — so that round's dialog offers no button at all. One
            // round would have shown one button across both halves and honoured it for only the first.
            int uploaded = BackgroundWork.abandonable(shell, "Uploading attachments for " + projectId + "…",
                    blobs::uploadPending);
            CommitResult result = BackgroundWork.run(shell, "Committing " + projectId + "…",
                    () -> WorkbenchSession.tracedVersioned("commit", projectId, base,
                            () -> commit.commit(author, message), r -> r.status().name(),
                            r -> r.isCommitted() ? r.newVersion().value() : null));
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
        } catch (OperationAbandoned stopped) {
            // Ahead of the catch-all below, and that order is the whole reason this is a type of its own. The
            // branch underneath queues the commit for the offline drain when the connectivity monitor says
            // offline — so an abandonment landing there would schedule, behind the user's back, the very work
            // they just asked to stop. Nothing to report as an error either: the safe point already says what is
            // true. Information and not an error, because nothing went wrong: the message is the safe point's
            // own, so the user is told what is still pending rather than being asked to interpret a stop.
            MessageDialog.openInformation(shell, "Commit — stopped", stopped.getMessage());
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
