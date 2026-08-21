package com.humanfactor.emf.swt.editor;

import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/**
 * A minimal side-by-side merge dialog for the conflicting-update case: one row per conflict from a
 * {@link VellumConnection.Merge}, each resolved <em>Take Theirs</em> (incoming) or <em>Keep Mine</em> (local), plus
 * <em>All Theirs</em>/<em>All Mine</em> shortcuts. It only <em>collects</em> the choices onto the merge (which the
 * shell then {@link VellumConnection.Merge#apply() applies}); the SWT-free rebase/merge logic lives in the connection.
 * This is the sample-shell counterpart of the RCP Merge Wizard over the same {@code MergeSession}.
 */
final class MergeDialog extends Dialog {

    private final VellumConnection.Merge merge;
    private Combo[] combos;

    MergeDialog(Shell parent, VellumConnection.Merge merge) {
        super(parent);
        this.merge = merge;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Resolve Conflicts");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);

        Label intro = new Label(area, SWT.WRAP);
        intro.setText("This model changed on the server while you had local edits. Choose a side for each conflict:");
        intro.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));

        Composite grid = new Composite(area, SWT.NONE);
        grid.setLayout(new GridLayout(2, false));
        grid.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        header(grid, "Conflict");
        header(grid, "Resolution");

        List<String> rows = merge.rows();
        combos = new Combo[rows.size()];
        for (int i = 0; i < rows.size(); i++) {
            Label label = new Label(grid, SWT.WRAP);
            label.setText(rows.get(i));
            label.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

            Combo combo = new Combo(grid, SWT.READ_ONLY);
            combo.setItems("Take Theirs (incoming)", "Keep Mine (local)");
            combo.select(0);
            merge.choose(i, false); // default every row to "Take Theirs" so the merge starts complete
            final int row = i;
            combo.addSelectionListener(SelectionListener.widgetSelectedAdapter(
                    e -> merge.choose(row, combo.getSelectionIndex() == 1)));
            combos[i] = combo;
        }

        Composite shortcuts = new Composite(area, SWT.NONE);
        shortcuts.setLayout(new GridLayout(2, true));
        shortcuts.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        bulk(shortcuts, "All Theirs", false);
        bulk(shortcuts, "All Mine", true);

        return area;
    }

    private static void header(Composite parent, String text) {
        Label label = new Label(parent, SWT.NONE);
        label.setText(text);
        label.setFont(parent.getFont());
    }

    private void bulk(Composite parent, String text, boolean mine) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(text);
        button.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        button.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            if (mine) {
                merge.keepAllMine();
            } else {
                merge.keepAllTheirs();
            }
            for (Combo combo : combos) {
                combo.select(mine ? 1 : 0);
            }
        }));
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, "Merge", true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }
}
