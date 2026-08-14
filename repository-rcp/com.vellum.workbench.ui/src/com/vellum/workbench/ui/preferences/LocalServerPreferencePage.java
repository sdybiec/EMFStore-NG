package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.DirectoryFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Local Vellum</b>: the embedded (child-process) server the workbench can run for offline/solo use — its
 * HTTP provider, port, data directory, and whether it starts automatically. These are really kit/launch knobs: the
 * page stores them, and {@code ChildProcessServerLauncher} reads them when it starts the server, so a change takes
 * effect the next time Local Vellum is (re)started.
 */
public final class LocalServerPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public LocalServerPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("The embedded \"Local Vellum\" server. Changes apply the next time it is started.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new ComboFieldEditor(VellumPreferences.LOCAL_HTTP_PROVIDER, "HTTP &provider:",
                new String[][] {
                        {"Automatic (Jetty if available)", VellumPreferences.PROVIDER_AUTO},
                        {"Built-in JDK server", VellumPreferences.PROVIDER_JDK},
                        {"Jetty", VellumPreferences.PROVIDER_JETTY},
                },
                getFieldEditorParent()));
        IntegerFieldEditor port = new IntegerFieldEditor(
                VellumPreferences.LOCAL_PORT, "&Port (0 = automatic):", getFieldEditorParent());
        port.setValidRange(0, 65535);
        addField(port);
        addField(new BooleanFieldEditor(
                VellumPreferences.LOCAL_AUTO_START, "&Start Local Vellum on launch", getFieldEditorParent()));
        addField(new DirectoryFieldEditor(
                VellumPreferences.LOCAL_DATA_DIR, "&Data directory:", getFieldEditorParent()));
    }
}
