package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.clientkit.sync.UpdatePreview;
import com.vellum.workbench.ui.actions.Hashes;
import com.vellum.rcp.ui.changetree.ChangeTree;
import com.vellum.workbench.ui.handlers.UpdateHandler;
import com.vellum.workbench.ui.preferences.PreferredChangeTreeSettings;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

/**
 * The Update preview dialog (M5; drill-down {@code vellum-rcp-commit-update-dialogs.md}): shows the incoming change
 * span of an {@link UpdatePreview} — the base→head jump, the number of incoming versions, and the incoming operations
 * as the same element-aware change tree the Commit dialog uses (kind icons, resolved element names) — before
 * {@link UpdateHandler} applies it. Confirming (the OK button reads <em>Update</em>) applies the update, which may in
 * turn open the Merge Wizard on a conflict.
 */
public final class UpdateDialog extends TitleAreaDialog {

    private final UpdatePreview preview;
    private final NameResolver names;
    private final String hint;

    public UpdateDialog(Shell parentShell, UpdatePreview preview, NameResolver names) {
        this(parentShell, preview, names, null);
    }

    /** With a line of context above the changes: who else is working where they land, or none for {@code null}. */
    public UpdateDialog(Shell parentShell, UpdatePreview preview, NameResolver names, String hint) {
        super(parentShell);
        this.preview = preview;
        this.names = names;
        this.hint = hint;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Update");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle("Incoming Changes");
        setMessage(preview.versionCount() + " incoming version(s); " + preview.overallCount() + " change(s).");

        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(1, false));

        com.vellum.rcp.ui.dialogs.HintLine.create(form, hint);
        new Label(form, SWT.NONE).setText(
                "From " + Hashes.shortHash(idOf(preview.base())) + " → " + Hashes.shortHash(idOf(preview.head())));

        Composite changes = ChangeTree.create(form, preview.incoming(), names, new PreferredChangeTreeSettings());
        GridData opData = new GridData(SWT.FILL, SWT.FILL, true, true);
        opData.heightHint = 180;
        changes.setLayoutData(opData);
        return area;
    }

    private static String idOf(com.humanfactor.emf.repository.version.VersionId version) {
        return version == null ? "—" : version.value();
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, "Update", true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }
}
