package com.vellum.workbench.ui.preferences;

import org.eclipse.jface.preference.ComboFieldEditor;
import org.eclipse.jface.preference.FieldEditorPreferencePage;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * <b>Vellum ▸ Editing</b>: how a model editor behaves when something edits the model outside its commands.
 *
 * <h2>Why this setting is worth a page of its own</h2>
 * An undo on a versioned model normally <em>removes</em> the entry its command recorded from the pending changes.
 * That stops being possible the moment anything is recorded on top of that entry — a view, a drag-and-drop
 * handler, a wizard, any code that edits the model directly rather than through a command. The undo still works,
 * by recording a reversing edit instead; the question this setting answers is what happens to the undos
 * <em>underneath</em>.
 *
 * <p>Discarding them, the default, keeps the pending change set clean: every later undo would otherwise add its
 * own reversing edit, and a change set full of edit-and-inverse pairs is harder to merge and relies on
 * commit-time canonization to cancel them. Keeping them costs exactly that, and buys back a history the user did
 * not lose control of — for an application whose edits are small and whose commits are frequent, plainly the
 * better trade. Neither is free, which is why it is a choice rather than a decision made for everyone.
 */
public final class EditingPreferencePage extends FieldEditorPreferencePage implements IWorkbenchPreferencePage {

    public EditingPreferencePage() {
        super(GRID);
    }

    @Override
    public void init(IWorkbench workbench) {
        setPreferenceStore(VellumPreferences.store());
        setDescription("Model editors record each command as one pending change, and an undo normally removes it. "
                + "When an edit made outside the editor's commands lands on top of a command's change, that "
                + "command can no longer be undone by removing it — the undo records a reversing change instead. "
                + "This is what happens to the undo history below that point.\n\n"
                + "Applies to models opened after the change.");
    }

    @Override
    protected void createFieldEditors() {
        addField(new ComboFieldEditor(VellumPreferences.UNDO_AFTER_DIVERGENCE, "After an outside edit, &undo:",
                new String[][] {
                        {"Stops being offered (keeps pending changes tidy)",
                                VellumPreferences.UNDO_DISCARD_HISTORY},
                        {"Keeps working, adding a reversing change each time",
                                VellumPreferences.UNDO_KEEP_COMPENSATING},
                },
                getFieldEditorParent()));
    }
}
