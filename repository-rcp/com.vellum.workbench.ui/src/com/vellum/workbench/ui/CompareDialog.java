package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.version.VersionId;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Shell;

/**
 * The Compare/Diff dialog (M7; drill-down {@code vellum-rcp-history-browser.md} §7): a read-only, attribute-level
 * change log for a {@link VersionDiff} — the operations transforming {@code from} into {@code to}, each labelled by
 * the same shared {@link OperationRenderer} the commit/update/merge trees use, so one version-to-version comparison
 * reads identically everywhere. Presentation only; the model computed the diff and its ordering.
 */
public final class CompareDialog extends TitleAreaDialog {

    private final VersionDiff diff;
    private final OperationRenderer renderer = OperationRenderer.basic();

    public CompareDialog(Shell parentShell, VersionDiff diff) {
        super(parentShell);
        this.diff = diff;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Compare Versions");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle("Changes " + Hashes.shortHash(idOf(diff.from())) + " → " + Hashes.shortHash(idOf(diff.to())));
        setMessage(diff.overallCount() + " change(s) in " + diff.compositeCount() + " operation(s).");

        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(1, false));

        List operations = new List(form, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData opData = new GridData(SWT.FILL, SWT.FILL, true, true);
        opData.heightHint = 200;
        opData.widthHint = 460;
        operations.setLayoutData(opData);
        if (diff.isEmpty()) {
            operations.add("(no changes between these versions)");
            operations.setEnabled(false);
        } else {
            for (var operation : diff.operations()) {
                operations.add(renderer.label(operation));
            }
        }
        return area;
    }

    private static String idOf(VersionId version) {
        return version == null ? "—" : version.value();
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        // Read-only: a single Close button, no destructive/apply action.
        createButton(parent, IDialogConstants.OK_ID, IDialogConstants.CLOSE_LABEL, true);
    }
}
