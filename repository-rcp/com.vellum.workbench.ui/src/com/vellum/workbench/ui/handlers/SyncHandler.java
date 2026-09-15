package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.workbench.ui.actions.OpenedProject;
import com.vellum.workbench.ui.dialogs.CommitDialog;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Sync action (spec §7.3): a locked update-then-commit performed as a single unit of work on the server. Unlike
 * the client-side Commit — which rejects if the branch moved on and makes the user Update first — Sync asks the server
 * to hold a lock across the update and the commit, so the two cannot interleave with another client's sync. This
 * handler mirrors {@link CommitHandler}'s preamble (connect + selected project + pending-blob upload), then routes
 * through {@link CommitViewModel#sync} rather than {@code commit}. A {@code CONFLICT} means an incoming change could
 * not be integrated automatically under the lock; the workspace is left untouched and the user is directed to Update
 * (resolving via the Merge Wizard) and Sync again.
 */
public final class SyncHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Sync", "Connect to a server first.");
            return null;
        }
        ProjectSpaceView project = BlobActions.selectedProject(event);
        if (project == null) {
            MessageDialog.openInformation(shell, "Sync", "Select a checked-out project.");
            return null;
        }
        // A local project is on no server, so there is nothing to sync with. The command enablement already gates this
        // (onServerProjectSelected); this guards the direct-invocation path too, with a clear message.
        if (!project.state().isOnServer()) {
            MessageDialog.openInformation(shell, "Sync",
                    project.projectId() + " is a local project. Share it to a server before you can sync.");
            return null;
        }
        String author = session.connection().session().map(UserSession::username).orElse("");

        try {
            // Off the display thread: opening materializes the model snapshot, and it is a read.
            OpenedProject opened = OpenedProject.open(shell, session, project);
            ProjectSpace space = opened.space();
            SyncGateway gateway = opened.sync();
            CommitViewModel commit = new CommitViewModel(project.projectId(), gateway);
            if (!commit.canCommit()) {
                MessageDialog.openInformation(shell, "Sync", "Nothing to commit on " + project.projectId()
                        + ". Use Update to pull incoming changes.");
                return null;
            }
            CommitDialog dialog = new CommitDialog(shell, commit, "Sync Changes");
            if (dialog.open() != Window.OK) {
                return null;
            }
            BlobService blobs = new BlobService(
                    new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(session.client()));
            // This round already stood alone, and it is the one round of a Sync where stopping is free: the
            // uploads walk a set, and abandoning between two of them leaves the uploaded ones deduplicated on
            // the server and the rest pending. So its dialog offers Stop waiting. The locked update-then-commit
            // below does not, and could not honestly — the server is holding a fleet-wide lock across it.
            int uploaded = BackgroundWork.abandonable(shell,
                    "Uploading attachments for " + project.projectId() + "…", blobs::uploadPending);
            String base = space.baseVersion().value(); // the version this sync applies onto (M10 §5 range)
            // STILL ON THE DISPLAY THREAD, and this one is not simply waiting for the fetch/apply split.
            //
            // Sync is a locked update-then-commit: the server holds a fleet-wide lock across the whole call, and
            // the update inside it mutates the model. Running it on a worker thread races editing; hopping the
            // apply back onto this loop would hold that lock while queueing behind the SWT event queue, which is
            // worse — every other writer in the fleet waits on this workbench's repaints. Neither is an
            // improvement on a freeze, so Sync keeps its freeze until it has an answer that is one.
            SyncResult result = WorkbenchSession.tracedVersioned("sync", project.projectId(), base,
                    () -> commit.sync(author, dialog.message()), r -> r.status().name(),
                    r -> r.isConflict() ? null : r.version().value());
            if (result.isConflict()) {
                MessageDialog.openWarning(shell, "Sync — conflict",
                        "Incoming changes conflict with your local changes on " + project.projectId()
                                + ". Your workspace is unchanged.\n\n"
                                + "Update " + project.projectId() + " to merge the incoming changes (resolving in the "
                                + "Merge Wizard), then Sync again.");
            } else {
                BlobActions.refreshNavigator(event);
                String blobNote = uploaded > 0 ? " (" + uploaded + " blob(s) uploaded)" : "";
                MessageDialog.openInformation(shell, "Sync",
                        "Synced " + project.projectId() + " at " + result.version().value() + blobNote + ".");
            }
        } catch (OperationAbandoned stopped) {
            // Ahead of the catch-all: a stop is not a failure, and "Could not sync" over a deliberate one is a
            // misreport of exactly the kind §4 says makes a stop button worse than no stop button.
            MessageDialog.openInformation(shell, "Sync — stopped", stopped.getMessage());
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Sync failed",
                    "Could not sync " + project.projectId() + ".\n\n" + failed.getMessage());
        }
        return null;
    }
}
