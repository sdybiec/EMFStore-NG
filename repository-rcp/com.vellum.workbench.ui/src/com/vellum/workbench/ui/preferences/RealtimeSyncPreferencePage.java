package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Real-time &amp; Sync</b>: whether realtime auto-update and presence are on, when an incoming peer commit
 * may land (ADR 0006 §10.4), and the timing knobs (presence heartbeat, auto-update debounce). Realtime on/off is the
 * same setting as the <em>Vellum ▸ Real-time Updates</em> menu toggle — the preference store is the source of truth,
 * the menu just reflects and flips it.
 */
public final class RealtimeSyncPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public RealtimeSyncPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Real-time collaboration and synchronization.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new BooleanFieldEditor(
                VellumPreferences.REALTIME_ENABLED, "&Apply peers' commits in real time", getFieldEditorParent()));
        // When a peer's commit may land while you are editing (ADR 0006 §10.4). "When committed" holds it until you
        // commit or revert, so an incoming change never disrupts an in-progress edit.
        addField(new ComboFieldEditor(VellumPreferences.REALTIME_ADMISSION, "Apply &incoming updates:",
                new String[][] {
                        {"Immediately", VellumPreferences.ADMISSION_IMMEDIATE},
                        {"When my edits are committed", VellumPreferences.ADMISSION_DEFER},
                },
                getFieldEditorParent()));
        addField(new BooleanFieldEditor(
                VellumPreferences.PRESENCE_ENABLED, "Show other &people editing (presence)", getFieldEditorParent()));
        IntegerFieldEditor heartbeat = new IntegerFieldEditor(
                VellumPreferences.PRESENCE_HEARTBEAT_SEC, "Presence &heartbeat (seconds):", getFieldEditorParent());
        heartbeat.setValidRange(5, 600);
        addField(heartbeat);
        // The label says "and show them mine" because it is one flag covering both directions, and because what is
        // published is uncommitted work rather than a location. A user ticking this should know that from the line.
        addField(new BooleanFieldEditor(VellumPreferences.SPECULATION_ENABLED,
                "Preview peers' &unsaved edits, and show them mine (speculation)", getFieldEditorParent()));
    }
}
