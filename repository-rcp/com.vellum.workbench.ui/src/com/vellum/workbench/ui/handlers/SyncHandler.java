package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.progress.OperationAbandoned;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.client.workspace.PushConflictException;
import com.humanfactor.emf.repository.client.workspace.SyncNotConvergedException;
import com.humanfactor.emf.repository.client.workspace.SyncRetry;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.files.ProjectSpaceFileNodeStore;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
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
import org.eclipse.swt.widgets.Display;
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
            // OFF THE DISPLAY THREAD, which it was not, and by a different route than the rest of this campaign.
            //
            // This used to call CommitViewModel.sync -- a locked update-then-commit, the server holding the
            // project's lock across two round trips -- inline. Both obvious fixes were dead ends and the comment
            // that stood here said so: a worker races editing because the update mutates the model, and hopping
            // the apply back would hold the lock behind the SWT event queue, which the kit itself refuses one
            // layer down (sync(log, policy) throws on an InteractiveMergePolicy for exactly that reason).
            //
            // The way out is to stop holding a lock. push() commits optimistically and rebases when the head
            // moved, so there is no tenure to hold across anything -- RebasingPush, reached here through
            // CommitViewModel, and the same loop WorkspaceProject.push has always used. It is also the shape the
            // browser tier defaults to, and not for latency: committing first is what makes recovery after an
            // uncertain commit exactly-once. docs/design/the-workbench-sync-lock.md is the decision.
            //
            // The update inside the loop still mutates the model, so it still belongs on this thread: the
            // lambda below fetches on the worker and hops ONLY the apply back with syncExec, inside the modal
            // dialog BackgroundWork opened -- the division UpdateHandler already makes, now reused rather than
            // repeated.
            final Display display = shell.getDisplay();
            final String message = dialog.message();
            VersionId landed = BackgroundWork.reporting(shell, "Syncing " + project.projectId() + "…", progress ->
                    WorkbenchSession.tracedVersioned("sync", project.projectId(), base,
                            () -> commit.push(author, message, space.baseVersion(), () -> {
                                progress.begin("Rebasing onto incoming changes", ProgressSink.UNKNOWN);
                                PendingUpdate fetched = gateway.fetchUpdate();
                                progress.done();
                                UpdateResult[] applied = new UpdateResult[1];
                                display.syncExec(() -> applied[0] = gateway.applyUpdate(fetched, progress));
                                return applied[0];
                            }, SyncRetry.defaults()),
                            version -> "SYNCED", VersionId::value));
            BlobActions.refreshNavigator(event);
            String blobNote = uploaded > 0 ? " (" + uploaded + " blob(s) uploaded)" : "";
            MessageDialog.openInformation(shell, "Sync",
                    "Synced " + project.projectId() + " at " + landed.value() + blobNote + ".");
        } catch (PushConflictException conflicted) {
            // The same outcome the locked sync reported as SyncResult.isConflict(), arriving as an exception
            // because the loop cannot answer with a version it never landed. The inbox is on the exception, so
            // opening the Merge Wizard straight from here is available and deliberately not done in this commit:
            // it changes what Sync does, where everything above only changes which thread it does it on.
            MessageDialog.openWarning(shell, "Sync — conflict",
                    "Incoming changes conflict with your local changes on " + project.projectId()
                            + ". Your workspace is unchanged.\n\n"
                            + "Update " + project.projectId() + " to merge the incoming changes (resolving in the "
                            + "Merge Wizard), then Sync again.");
        } catch (SyncNotConvergedException busy) {
            // New, and only reachable now: the locked sync could not run out of attempts because it did not
            // retry. Other clients kept landing versions faster than this one could rebase onto them.
            MessageDialog.openInformation(shell, "Sync — still busy",
                    project.projectId() + " is being changed faster than this workspace could rebase onto it: "
                            + busy.getMessage() + "\n\nYour local changes are unchanged and still pending. Try "
                            + "again, or Update and Commit when the project is quieter.");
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
