package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Change Views</b>: how the change tree shared by the Commit, Update and Compare dialogs presents a change
 * set — auto-expand threshold, the size past which it switches to a virtual (lazy) tree, whether it shows per-type
 * element icons, how an affected element is labelled, and whether the filter box remembers its last text.
 */
public final class ChangeViewsPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public ChangeViewsPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("The change tree shown by Commit, Update and Compare.");
    }

    @Override
    protected void createFieldEditors() {
        IntegerFieldEditor expand = new IntegerFieldEditor(
                VellumPreferences.CHANGE_AUTO_EXPAND_LIMIT, "Auto-&expand up to (roots):", getFieldEditorParent());
        expand.setValidRange(0, 100_000);
        addField(expand);
        IntegerFieldEditor lazy = new IntegerFieldEditor(
                VellumPreferences.CHANGE_LAZY_THRESHOLD, "Use a &virtual tree past (roots):", getFieldEditorParent());
        lazy.setValidRange(0, 1_000_000);
        addField(lazy);
        addField(new BooleanFieldEditor(
                VellumPreferences.CHANGE_SHOW_TYPE_ICONS, "Show element &type icons", getFieldEditorParent()));
        addField(new ComboFieldEditor(VellumPreferences.CHANGE_NAME_DISPLAY, "Label elements by:",
                new String[][] {
                        {"Name", VellumPreferences.NAME_DISPLAY_NAME},
                        {"Id", VellumPreferences.NAME_DISPLAY_ID},
                        {"Name and id", VellumPreferences.NAME_DISPLAY_BOTH},
                },
                getFieldEditorParent()));
        addField(new BooleanFieldEditor(
                VellumPreferences.CHANGE_REMEMBER_FILTER, "&Remember the last filter text", getFieldEditorParent()));
    }
}
