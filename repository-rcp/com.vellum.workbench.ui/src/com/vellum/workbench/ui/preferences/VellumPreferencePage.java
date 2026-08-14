package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * The <b>Vellum</b> preference page (Window ▸ Preferences): the default server connection the Connect dialog prefills
 * — host, port, TLS, username. Realtime auto-update is controlled by its own toggle (Vellum ▸ Real-time Updates), so
 * it is not duplicated here. A grid {@link FieldEditorPreferencePage} over {@link VellumPreferences#store()}.
 */
public final class VellumPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public VellumPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Default connection for Vellum ▸ Connect. Real-time updates are toggled from the Vellum menu.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new StringFieldEditor(VellumPreferences.SERVER_HOST, "Default server &host:", getFieldEditorParent()));
        IntegerFieldEditor port =
                new IntegerFieldEditor(VellumPreferences.SERVER_PORT, "Default &port:", getFieldEditorParent());
        port.setValidRange(1, 65535);
        addField(port);
        addField(new StringFieldEditor(VellumPreferences.SERVER_USER, "Default &username:", getFieldEditorParent()));
        addField(new BooleanFieldEditor(
                VellumPreferences.SERVER_TLS, "Use &TLS (https) by default", getFieldEditorParent()));
        // When a peer's commit may land while you are editing (ADR 0006 §10.4). "Defer" holds it until you commit or
        // revert, so an incoming change never disrupts an in-progress edit.
        addField(new ComboFieldEditor(VellumPreferences.REALTIME_ADMISSION, "Apply &incoming updates:",
                new String[][] {
                        {"Immediately", "immediate"},
                        {"When my edits are committed", "defer"},
                },
                getFieldEditorParent()));
    }
}
