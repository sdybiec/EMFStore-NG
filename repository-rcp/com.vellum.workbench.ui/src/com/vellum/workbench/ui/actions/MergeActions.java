package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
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
 * <h2>What crosses, and why it is safe</h2>
 * {@code space.project()} crosses to the worker with the read, because building the row descriptions is model
 * work rather than a widget call. It is safe from a concurrent edit for the reason {@link ShareActions} records
 * for its whole-project encode: <b>the modal dialog is the lock on editing.</b> The wizard then opens on the
 * display thread, where a modal dialog belongs.
 *
 * <p>Failures are <b>not</b> handled here, because the two callers want different things from one: the
 * auto-update reaction returns {@code false} and leaves the project badged, while the Update action reports to
 * the user who asked for it. A helper that picked one would have to be bypassed by the other.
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
        return BackgroundWork.run(shell, taskName, () -> {
            ConflictInbox inbox = sync.conflicts();
            return new MergeSession(inbox, MergeDescriptions.forInbox(space.project(), inbox));
        });
    }
}
