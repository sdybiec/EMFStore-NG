package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.jface.preference.RadioGroupFieldEditor;
import org.eclipse.jface.preference.StringFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * The <b>Vellum</b> root preference page (Window ▸ Preferences ▸ Vellum): the default server connection the Connect
 * dialog prefills — host, port, TLS, username — plus connection timeout and start-up reconnect. The realtime, change
 * view, conflict, attachment, embedded-server, diagnostics and appearance settings live on child pages. A grid
 * {@link FieldEditorPreferencePage} over {@link VellumPreferences#store()}.
 */
public final class VellumPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public VellumPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Default connection for Vellum ▸ Connect. Expand the tree for real-time, change-view, "
                + "conflict, attachment, embedded-server and appearance settings.");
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
        IntegerFieldEditor timeout = new IntegerFieldEditor(
                VellumPreferences.CONNECT_TIMEOUT_MS, "Connection &timeout (ms):", getFieldEditorParent());
        timeout.setValidRange(500, 600_000);
        addField(timeout);
        addField(new BooleanFieldEditor(
                VellumPreferences.AUTO_RECONNECT, "&Reconnect to the last server on start-up", getFieldEditorParent()));
        addField(new BooleanFieldEditor(VellumPreferences.REMEMBER_PASSWORD,
                "Remember my pass&word (stored in the platform's secure storage)", getFieldEditorParent()));
        addField(new RadioGroupFieldEditor(VellumPreferences.CONNECT_PLAINTEXT_POLICY,
                "Sending your password over an unencrypted (non-TLS) connection to a remote host:", 1,
                new String[][] {
                    {"War&n before connecting", VellumPreferences.PLAINTEXT_WARN},
                    {"Re&fuse to connect", VellumPreferences.PLAINTEXT_REFUSE},
                    {"A&llow silently", VellumPreferences.PLAINTEXT_SILENT},
                },
                getFieldEditorParent(), true));
    }
}
