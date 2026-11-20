package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.services.PresenceHints;
import com.vellum.workbench.ui.services.PresenceService;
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
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.actions.BlobActions;
import com.vellum.rcp.ui.MergeActions;
import com.vellum.workbench.ui.actions.OpenedProject;
import com.vellum.rcp.ui.dialogs.CommitDialog;
import com.vellum.rcp.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.preferences.PreferredChangeTreeSettings;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Sync action (spec §7.3): a locked update-then-commit performed as a single unit of work on the server. Unlike
 * the client-side Commit — which rejects if the branch moved on and makes the user Update first — Sync asks the server
 * to hold a lock across the update and the commit, so the two cannot interleave with another client's sync. This
 * handler mirrors {@link CommitHandler}'s preamble (connect + selected project + pending-blob upload), then routes
 * through {@link CommitViewModel#push} — an optimistic commit-with-rebase, not the locked
 * {@code sync} it was written against.
 *
 * <h2>The conflict path is an interactive merge, not a message</h2>
 * A refused push arrives as {@link PushConflictException} carrying the inbox it aborted on, and this handler opens
 * the {@link MergeWizard} over it and then lands the same message — so the common outcome of syncing a project
 * someone else is working on is one dialog the user can act in, rather than a warning that names two menu items.
 * {@code docs/design/the-workbench-sync-lock.md} §9a is the measurement that made that the common outcome: through
 * a default gateway the rebase rounds are unreachable, so every moved head converts to a conflict.
 *
 * <p>This paragraph used to say the opposite — that a {@code CONFLICT} left the workspace untouched and the user
 * was <i>"directed to Update (resolving via the Merge Wizard) and Sync again."</i> That was true of the locked
 * {@code sync} and then true of the optimistic push for one commit; it is left named here rather than quietly
 * replaced because the three behaviours are each correct for their own commit and a reader bisecting this file
 * needs to know which one they are looking at.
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
            CommitDialog dialog = new CommitDialog(shell, commit, "Sync Changes", new PreferredChangeTreeSettings(),
                    PresenceService.get().hintFor(project, commit.preview().operations(),
                            PresenceHints.Direction.OUTGOING));
            if (dialog.open() != Window.OK) {
                return null;
            }
            BlobService blobs = new BlobService(
                    new ProjectSpaceFileNodeStore(space), new HttpBlobTransport(session.client()));
            // This round already stood alone, and it is the one round of a Sync where stopping is free: the
            // uploads walk a set, and abandoning between two of them leaves the uploaded ones deduplicated on
            // the server and the rest pending. So its dialog offers Stop waiting. The commit-with-rebase below
            // does not: stopping mid-loop would leave the user unable to say whether their commit landed, which
            // is the one thing push's exactly-once recovery exists to answer. (While this was the LOCKED sync the
            // reason was different and simpler -- the server was holding a fleet-wide lock across it -- and that
            // is worth not conflating, because a reader who takes the old reason forward concludes the stop could
            // be offered now that the lock is gone.)
            int uploaded = BackgroundWork.abandonable(shell,
                    "Uploading attachments for " + project.projectId() + "…", blobs::uploadPending);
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
            // The attempt itself is land() below -- which is where the thread division lives, because the
            // conflict path invokes the same attempt a second time after the merge.
            final String message = dialog.message();
            VersionId landed;
            try {
                landed = land(shell, project.projectId(), author, message, commit, space, gateway);
            } catch (PushConflictException conflicted) {
                // THE WIZARD OPENS HERE, which it did not: this branch used to print the conflict and send the
                // user to Update → Merge Wizard → Sync by hand. What changed the arithmetic is not the code but
                // a measurement -- see §9a of docs/design/the-workbench-sync-lock.md. Through a default gateway
                // the conflict detection is AlwaysConflictDetection (spec §8.3's coarse Phase-3 default: ANY
                // incoming change against ANY local pending change), and inside a push loop both are non-empty
                // by construction. So *any* moved head lands here, which makes this the ORDINARY outcome of
                // syncing a project anyone else is working on, not the rare one it was deferred as.
                landed = mergeThenLand(shell, event, project.projectId(), conflicted, author, message,
                        commit, space, gateway);
                if (landed == null) {
                    return null; // dismissed, unreadable or conflicted again — each already reported
                }
            }
            BlobActions.refreshNavigator(event);
            String blobNote = uploaded > 0 ? " (" + uploaded + " blob(s) uploaded)" : "";
            MessageDialog.openInformation(shell, "Sync",
                    "Synced " + project.projectId() + " at " + landed.value() + blobNote + ".");
        } catch (SyncNotConvergedException busy) {
            // New, and only reachable now: the locked sync could not run out of attempts because it did not
            // retry. Other clients kept landing versions faster than this one could rebase onto them.
            // THIS MESSAGE USED TO NAME THE WRONG CAUSE, and §9a's reasoning applied to this branch is what
            // found it. It said the project "is being changed faster than this workspace could rebase onto it"
            // -- the head-moved story. But a head that moved makes update() answer CONFLICT under
            // AlwaysConflictDetection, which LEAVES the loop as a PushConflictException; it does not spend the
            // budget. The arm that actually loops is the one that waits without updating, which is a lock held
            // by another client. So the sentence explained the one cause that cannot produce it.
            //
            // It is not reworded to assert the other cause either: the loop now carries the last wait's cause
            // into the exception's detail (SyncWait.Cause#giveUpDetail), so busy.getMessage() says which it was
            // and this dialog does not have to guess.
            MessageDialog.openInformation(shell, "Sync — still busy",
                    "Sync kept being refused on " + project.projectId() + ":\n\n" + busy.getMessage()
                            + "\n\nYour local changes are unchanged and still pending. Try again when the "
                            + "project is quieter.");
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

    /**
     * One optimistic commit-with-rebase, on a worker, reported in a modal progress dialog.
     *
     * <h2>Why this is a method and not the body it used to be</h2>
     * Because it is invoked <b>twice</b> now: once optimistically, and once more after an interactive merge has
     * resolved what the headless policy declined. Extracting it is what makes the second attempt the <em>same</em>
     * attempt rather than a second spelling of it — and the base version is re-read here rather than captured by
     * the caller precisely so the second attempt reports the post-merge base in the trace instead of the stale
     * one the first attempt was refused for.
     *
     * <p>The update inside the loop still mutates the model, so it still belongs on the display thread: the
     * lambda fetches on the worker and hops <em>only</em> the apply back with {@code syncExec}, inside the modal
     * dialog {@link BackgroundWork} opened. That is {@code UpdateHandler}'s division, reused rather than
     * repeated.
     */
    private static VersionId land(Shell shell, String projectId, String author, String message,
            CommitViewModel commit, ProjectSpace space, SyncGateway gateway) {
        final Display display = shell.getDisplay();
        String base = space.baseVersion().value(); // the version this attempt applies onto (M10 §5 range)
        // Marked so an auto-update holds off until this is over; see AutoUpdater#whileSyncing.
        SyncEngineService.get().markSyncing(projectId);
        try {
            return attempt(shell, display, base, projectId, author, message, commit, space, gateway);
        } finally {
            SyncEngineService.get().clearSyncing(projectId);
        }
    }

    private static VersionId attempt(Shell shell, Display display, String base, String projectId, String author,
            String message, CommitViewModel commit, ProjectSpace space, SyncGateway gateway) {
        return BackgroundWork.reporting(shell, "Syncing " + projectId + "…", progress ->
                WorkbenchSession.tracedVersioned("sync", projectId, base,
                        () -> commit.push(author, message, space.baseVersion(), () -> {
                            progress.begin("Rebasing onto incoming changes", ProgressSink.UNKNOWN);
                            PendingUpdate fetched = gateway.fetchUpdate();
                            progress.done();
                            UpdateResult[] applied = new UpdateResult[1];
                            display.syncExec(() -> applied[0] = gateway.applyUpdate(fetched, progress));
                            return applied[0];
                        }, SyncRetry.defaults()),
                        version -> "SYNCED", VersionId::value));
    }

    /**
     * Resolve the refused push in the Merge Wizard, then land the same message — or {@code null}, having already
     * told the user why not.
     *
     * <h2>Why the re-attempt is part of this and not a second Sync the user invokes</h2>
     * It is not new behaviour bolted onto a resolution; it is <b>the loop's own stale-base branch, finished</b>.
     * {@code RebasingPush} answers a moved head by updating and re-committing, and it threw only because the
     * gateway's policy <em>declined</em> to resolve. The wizard is that policy answering — later, and by asking a
     * person. Stopping at the resolution would leave the user's typed message uncommitted and send them back to
     * Sync for the attempt the loop was already making, which is the papercut this change exists to remove
     * rather than relocate.
     *
     * <p><b>One wizard per invocation, deliberately.</b> If the head moves again while the merge is open, the
     * re-attempt refuses too and that is reported — it does not re-open the wizard. An interactive loop with no
     * bound is a worse failure than a second click: {@code SyncRetry}'s budget bounds the <em>automatic</em>
     * attempts precisely because nothing bounds a human, and re-entering here would hand a busy project a
     * sequence of wizards the user cannot get out of except by cancelling.
     *
     * <p>The three ways out all return {@code null} after reporting, and they are genuinely different outcomes
     * rather than one failure with three messages: <b>unreadable</b> (the inbox could not be described), the user
     * <b>dismissed</b> the wizard, and <b>conflicted again</b>.
     *
     * <p><b>The badge follows the workspace, not the dialog</b>, and it took a correction to get right: set when
     * the conflict appears, cleared when the merge actually applies — and then <em>set again</em> if the
     * re-attempt finds a new conflict. The first version of this method cleared it and stopped, which left the
     * project unbadged while a dialog told the user it was conflicted. A dialog is dismissed; the badge is what
     * is still there tomorrow, and it is what the Model Explorer and the Vellum menu read.
     */
    private static VersionId mergeThenLand(Shell shell, ExecutionEvent event, String projectId,
            PushConflictException conflicted, String author, String message,
            CommitViewModel commit, ProjectSpace space, SyncGateway gateway) {
        SyncEngineService.get().markConflicted(projectId); // badged until the merge applies, not until it opens
        MergeSession merge;
        try {
            // MergeActions.describe, NOT readConflicts: the exception carried the inbox the push aborted on, so
            // there is no round trip to make and nothing to fork. Re-reading would also be wrong rather than
            // merely wasteful -- the head can move again in between, and the user would be shown conflicts that
            // are not the ones their push was refused for.
            merge = MergeActions.describe(conflicted.inbox(), space);
        } catch (RuntimeException unreadable) {
            MessageDialog.openError(shell, "Sync — conflict",
                    "Incoming changes conflict with your local changes on " + projectId + ", and the conflicts "
                            + "could not be described.\n\n" + unreadable.getMessage()
                            + "\n\nYour workspace is unchanged and your changes are still pending.");
            BlobActions.refreshNavigator(event);
            return null;
        }
        if (new WizardDialog(shell, new MergeWizard(projectId, merge, gateway)).open() != Window.OK) {
            // Cancelled, or the apply did not land as MERGED -- the wizard reports that reason in its own page
            // and stays open, so by the time it closes not-OK the user has seen it. The badge stays.
            MessageDialog.openInformation(shell, "Sync — not merged",
                    projectId + " was not merged, so nothing was committed. Your changes are still pending, and "
                            + projectId + " stays flagged as conflicted until a merge applies.");
            BlobActions.refreshNavigator(event);
            return null;
        }
        SyncEngineService.get().clearConflicted(projectId);
        try {
            return land(shell, projectId, author, message, commit, space, gateway);
        } catch (PushConflictException again) {
            // BADGE IT AGAIN. The clear above was right -- the conflict the wizard was opened for did resolve --
            // but this is a NEW unresolved conflict, and the first version of this method left the project
            // unbadged while telling the user in a dialog that it was conflicted. A dialog is dismissed and the
            // badge is what is still there tomorrow; of the two, the badge is the one the Model Explorer and the
            // Vellum menu read. Found by reading this method back rather than by a test, and the test came after.
            SyncEngineService.get().markConflicted(projectId);
            // The merge DID apply, so this is not the same conflict reported twice: somebody landed a version
            // while the wizard was open. Saying so matters, because "merged but not committed" and "not merged"
            // leave the workspace in different states and want different next moves from the user.
            MessageDialog.openWarning(shell, "Sync — conflict",
                    "The merge applied, but " + projectId + " changed again while it was open, and the new "
                            + "incoming changes conflict with yours.\n\n"
                            + "Your merge is kept and your changes are still pending. Sync again to resolve the "
                            + "new conflict.");
            BlobActions.refreshNavigator(event);
            return null;
        }
    }
}
