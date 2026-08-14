package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.BooleanFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.jface.preference.IntegerFieldEditor;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Attachments</b>: how file attachments (blobs) are opened and how much of the local blob cache to keep.
 */
public final class AttachmentsPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public AttachmentsPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("File attachments and the local blob cache.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new BooleanFieldEditor(VellumPreferences.BLOB_OPEN_EXTERNAL,
                "Open attachments in the &system application", getFieldEditorParent()));
        IntegerFieldEditor cache = new IntegerFieldEditor(
                VellumPreferences.BLOB_CACHE_MAX_MB, "Local blob cache &limit (MB):", getFieldEditorParent());
        cache.setValidRange(0, 1_000_000);
        addField(cache);
    }
}
