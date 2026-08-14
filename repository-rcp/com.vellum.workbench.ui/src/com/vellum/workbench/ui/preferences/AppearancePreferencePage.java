package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Appearance</b>: presentation choices that are not tied to any one view. Currently how version and commit
 * timestamps are rendered — relative ("2 hours ago"), absolute (locale date/time), or ISO-8601.
 */
public final class AppearancePreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public AppearancePreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Presentation options.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new ComboFieldEditor(VellumPreferences.DATE_FORMAT, "Show &timestamps as:",
                new String[][] {
                        {"Relative (2 hours ago)", VellumPreferences.DATE_RELATIVE},
                        {"Absolute (locale date and time)", VellumPreferences.DATE_ABSOLUTE},
                        {"ISO-8601", VellumPreferences.DATE_ISO},
                },
                getFieldEditorParent()));
    }
}
