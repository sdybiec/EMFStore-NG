package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder.UndoAfterDivergence;
import com.humanfactor.emf.repository.clientkit.emf.StaleEditException;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Applies the workbench's editing preferences to a freshly built change recorder.
 *
 * <h2>Why the translation lives here and not at either end</h2>
 * {@code com.vellum.workbench.ui} owns the preference and knows nothing about {@code repository-clientkit-emf} —
 * it stores a string, deliberately, because a UI bundle importing an SDK enum to render a combo would put the kit
 * on the workbench's own dependency list for no gain. The recorder, at the other end, is headless and has no idea
 * a workbench exists. This bundle depends on both and is the only place that can join them, which is exactly what
 * it is for.
 *
 * <p>Unknown or absent values fall back to the recorder's own default rather than throwing. A preference file is
 * user-editable and survives version changes: a value written by a newer build, or by hand, must not stop a model
 * from opening. Falling back to {@code DISCARD_HISTORY} is also the safe direction — it is the conservative mode
 * for the change package, so a garbled setting cannot quietly turn on the one that grows it.
 */
final class RecorderSettings {

    /** The title of the warning a refused stale edit raises; a test waits for it by this name. */
    static final String EDIT_NOT_RECORDED = "Edit not recorded";

    private static final PlatformLog LOG = PlatformLog.forClass(RecorderSettings.class); // ADR 0010

    private RecorderSettings() {
    }

    /**
     * Sets the recorder's undo-after-divergence mode from the preference, and returns the recorder.
     *
     * <p>Read once, when the recorder is built. Changing the preference therefore reaches models opened
     * afterwards, which the preference page says out loud. A live push would mean holding every open recorder in
     * a listener on the static preference store, and nothing disposes the recorder a {@link VellumLiveResource}
     * installs — a generated editor's dispose is generated code — so that listener would outlive every editor
     * that was ever opened. A stated limit beats a leak.
     */
    static CommandStackChangeRecorder configured(CommandStackChangeRecorder recorder) {
        recorder.undoAfterDivergence(undoAfterDivergence());
        recorder.onRecordingFailure(RecorderSettings::recordingFailed);
        return recorder;
    }

    /**
     * Tells the user when an edit was not recorded, which the recorder cannot: it may neither throw at its command
     * stack nor show a dialog, so this sink is the only way the news reaches anyone. Until it was installed, the
     * workbench left it unset, and a failed durable write was counted and seen by nobody.
     *
     * <p><b>A stale edit gets a warning the user cannot miss.</b> An editor that never showed a remote commit, the
     * generated editor today, records the user's next edit against what it showed, and that edit used to overwrite
     * the remote change on the server with nobody told. The recorder now refuses it; this says so, and how to see
     * the model as it is. Opened asynchronously because the sink runs inside the command stack's own notification,
     * where a modal loop would re-enter it.
     *
     * <p>Any other failure, a pending log that cannot be written for one, goes to the platform log with its cause.
     * That is less than a dialog, and it is more than the nothing it replaces.
     */
    private static void recordingFailed(RuntimeException failure) {
        if (failure instanceof StaleEditException stale) {
            LOG.warn("an edit made against a stale view of the model was refused: " + stale.getMessage());
            Display display = Display.getDefault();
            display.asyncExec(() -> MessageDialog.openWarning(shell(display), EDIT_NOT_RECORDED,
                    "This editor was showing an older version of the model: another commit has changed what you "
                            + "just edited since the editor last showed it. Your edit was not recorded and will not "
                            + "be committed, so the other change is kept.\n\n"
                            + "Close and reopen the editor to see the model as it is now.\n\n"
                            + String.join("\n", stale.differences())));
            return;
        }
        LOG.warn("an edit could not be recorded, so it will not be committed", failure);
    }

    private static Shell shell(Display display) {
        IWorkbenchWindow window = PlatformUI.isWorkbenchRunning()
                ? PlatformUI.getWorkbench().getActiveWorkbenchWindow() : null;
        return window != null ? window.getShell() : display.getActiveShell();
    }

    /** The configured mode, or {@link UndoAfterDivergence#DISCARD_HISTORY} when the stored value is not one we know. */
    static UndoAfterDivergence undoAfterDivergence() {
        return VellumPreferences.UNDO_KEEP_COMPENSATING.equals(VellumPreferences.getUndoAfterDivergence())
                ? UndoAfterDivergence.KEEP_COMPENSATING
                : UndoAfterDivergence.DISCARD_HISTORY;
    }
}
