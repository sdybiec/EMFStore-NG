package com.vellum.rcp.ui;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.vellum.rcp.ui.BackgroundWork;
import org.eclipse.swt.widgets.Shell;

/**
 * Reading the conflict inbox for the Merge Wizard, off the display thread.
 *
 * <h2>Why this is not two lines at each call site</h2>
 * Because it was, and one of the two copies was a freeze. {@code SyncGateway.conflicts()} looks like an accessor
 * and is a <b>server round trip</b> — {@code ControllerSyncGateway.conflicts} calls
 * {@code controller.previewUpdate()} to get the incoming span before it can build the unified inbox. The
 * auto-update path had already learned this ({@code WorkbenchAutoUpdateReactions#openMergeWizard} was on
 * {@code display-thread-transport-calls.txt} for it and was fixed with exactly the wrap below), while
 * {@code UpdateHandler}'s {@code CONFLICT} branch still called it inline and kept that handler on the list.
 *
 * <p>The inventory's note for that entry blamed <em>"the residual apply"</em>, which had in fact already been
 * fixed — the apply hops back with {@code syncExec} inside the modal dialog. The note had outlived its reason
 * while the entry stayed true for a different one, which is the hazard of writing down a cause instead of
 * reading the chain the guard prints.
 *
 * <h2>What crosses, and what does not</h2>
 * Only the round trip crosses to the worker. The row descriptions, which read the project, are built on the
 * model's thread ({@code ProjectSpace#onModelThread}): inline for a copy, the display thread for a live model. They
 * used to be built on the worker too, on the ground {@link ShareActions} gives for its whole-project encode, that
 * <b>the modal dialog is the lock on editing</b>. That holds against the user's edits and not against a live model's
 * own readers: its editors repaint from it while the dialog is up. The wizard then opens on the display thread,
 * where a modal dialog belongs.
 *
 * <p>Failures are <b>not</b> handled here, because the two callers want different things from one: the
 * auto-update reaction returns {@code false} and leaves the project badged, while the Update action reports to
 * the user who asked for it. A helper that picked one would have to be bypassed by the other.
 *
 * <h2>The third caller makes no round trip at all</h2>
 * {@code SyncHandler} opens the same wizard over the inbox a {@code PushConflictException} carried, so it calls
 * {@link #describe} rather than {@link #readConflicts} — see that method for why re-reading there would be a
 * correctness bug and not merely a wasted trip.
 */
public final class MergeActions {

    private MergeActions() {
    }

    /**
     * Reads {@code sync}'s conflict inbox and builds the {@link MergeSession} the Merge Wizard renders, under
     * {@link BackgroundWork} so the round trip inside {@code conflicts()} does not freeze the workbench.
     *
     * @throws RuntimeException whatever the read threw — an unreachable server reaches the caller, which decides
     *                          whether that is a dialog or a badge
     */
    public static MergeSession readConflicts(Shell shell, String taskName, SyncGateway sync, ProjectSpace space) {
        // The round trip on the worker; the rows, which read the model, on the model's thread. They were built on the
        // worker too, under the modal-dialog-is-the-lock argument above, which holds for a copy and not for a live
        // model: its editors repaint from it while the dialog is up. Slice 5's conflict test found it as a breach.
        ConflictInbox inbox = BackgroundWork.run(shell, taskName, sync::conflicts);
        return space.onModelThread(() -> describe(inbox, space));
    }

    /**
     * Builds the same {@link MergeSession} over an inbox the caller <b>already holds</b> — no shell, no task name
     * and no fork, because there is no round trip left to make.
     *
     * <h2>Why this is not {@link #readConflicts} with the read skipped</h2>
     * Everything above is about {@code conflicts()} being a server round trip wearing an accessor's name. A
     * {@link com.humanfactor.emf.repository.client.workspace.PushConflictException} carries the inbox the push
     * aborted on, so the Sync path has <em>already paid for that trip</em> and re-reading would be a second one —
     * worse than wasteful, because the head can have moved again in between and the user would then be shown
     * conflicts that are not the ones their push was refused for.
     *
     * <p>So this method needs no {@link BackgroundWork} wrap, and giving it one would be the mistake rather than
     * the caution: {@link MergeDescriptions#forInbox} resolves names against the in-memory project and touches no
     * transport, and a modal progress dialog that flashes for a millisecond is a worse answer than no dialog. The
     * check that this stays true is not a reviewer's memory — {@code DisplayThreadTransportCallsTest} walks the
     * bytecode and would put {@code SyncHandler} back on the inventory the moment anything reachable from here
     * makes a call.
     */
    public static MergeSession describe(ConflictInbox inbox, ProjectSpace space) {
        return new MergeSession(inbox, MergeDescriptions.forInbox(space.project(), inbox));
    }
}
