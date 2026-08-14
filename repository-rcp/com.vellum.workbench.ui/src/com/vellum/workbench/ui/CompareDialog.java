package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.VersionDiff;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.version.VersionId;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.jface.viewers.TreeViewer;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/**
 * The Compare/Diff dialog (M7; drill-down {@code vellum-rcp-history-browser.md} §7): a read-only change log for a
 * {@link VersionDiff} — the operations transforming {@code from} into {@code to}, shown as the same element-aware
 * change tree (kind icons, resolved names) the commit/update/merge surfaces use, so one version-to-version comparison
 * reads identically everywhere. Presentation only; the model computed the diff and its ordering.
 */
public final class CompareDialog extends TitleAreaDialog {

    private final VersionDiff diff;
    private final NameResolver names;

    public CompareDialog(Shell parentShell, VersionDiff diff, NameResolver names) {
        super(parentShell);
        this.diff = diff;
        this.names = names;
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

        if (diff.isEmpty()) {
            Label none = new Label(form, SWT.NONE);
            none.setText("(no changes between these versions)");
            none.setEnabled(false);
            none.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        } else {
            TreeViewer changes = new TreeViewer(form, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
            GridData opData = new GridData(SWT.FILL, SWT.FILL, true, true);
            opData.heightHint = 200;
            opData.widthHint = 460;
            changes.getControl().setLayoutData(opData);
            changes.setContentProvider(new ChangeTreeContentProvider());
            changes.setLabelProvider(new ChangeTreeLabelProvider(names));
            changes.setInput(diff.operations());
            changes.expandToLevel(2); // roots + each op's affected element / first-level sub-operations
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
