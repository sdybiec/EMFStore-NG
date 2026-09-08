package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder.UndoAfterDivergence;
import com.vellum.workbench.ui.preferences.VellumPreferences;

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
        return recorder;
    }

    /** The configured mode, or {@link UndoAfterDivergence#DISCARD_HISTORY} when the stored value is not one we know. */
    static UndoAfterDivergence undoAfterDivergence() {
        return VellumPreferences.UNDO_KEEP_COMPENSATING.equals(VellumPreferences.getUndoAfterDivergence())
                ? UndoAfterDivergence.KEEP_COMPENSATING
                : UndoAfterDivergence.DISCARD_HISTORY;
    }
}
