package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Diagnostics</b>: opt-in capture of the sync trace (the per-sync diagnostic record shown in the developer
 * tools). Off by default; recording adds a small amount of work to each sync.
 */
public final class DiagnosticsPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public DiagnosticsPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Developer diagnostics.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new BooleanFieldEditor(
                VellumPreferences.DIAG_TRACE_ENABLED, "Record the sync &trace", getFieldEditorParent()));
    }
}
