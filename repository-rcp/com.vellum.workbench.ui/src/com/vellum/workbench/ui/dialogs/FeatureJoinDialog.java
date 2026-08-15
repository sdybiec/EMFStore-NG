package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Declares (or edits) one feature-convergence rule (ADR&nbsp;0009 Tier&nbsp;A): a feature name and the
 * {@link RegisterJoin} kind its concurrent writes converge by. Used by the <b>Vellum ▸ Conflicts</b> preference page.
 * OK is disabled until a non-blank feature name is entered.
 */
public final class FeatureJoinDialog extends Dialog {

    private static final RegisterJoin[] KINDS = RegisterJoin.values();

    private Text featureText;
    private Combo kindCombo;

    private String feature;
    private RegisterJoin kind;

    public FeatureJoinDialog(Shell parent, String feature, RegisterJoin kind) {
        super(parent);
        this.feature = feature == null ? "" : feature;
        this.kind = kind == null ? RegisterJoin.MAX : kind;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText(feature.isBlank() ? "Add Feature Convergence" : "Edit Feature Convergence");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayout(new GridLayout(2, false));
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        new Label(form, SWT.NONE).setText("Feature name:");
        featureText = new Text(form, SWT.BORDER);
        featureText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        featureText.setText(feature);
        featureText.setToolTipText("The attribute/feature name whose concurrent writes converge automatically.");
        featureText.addModifyListener(e -> updateOkEnabled());

        new Label(form, SWT.NONE).setText("Convergence:");
        kindCombo = new Combo(form, SWT.READ_ONLY | SWT.DROP_DOWN);
        for (RegisterJoin k : KINDS) {
            kindCombo.add(k.label());
        }
        kindCombo.select(indexOf(kind));
        kindCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return area;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        super.createButtonsForButtonBar(parent);
        updateOkEnabled();
    }

    private void updateOkEnabled() {
        var ok = getButton(IDialogConstants.OK_ID);
        if (ok != null) {
            ok.setEnabled(!featureText.getText().trim().isBlank());
        }
    }

    @Override
    protected void okPressed() {
        feature = featureText.getText().trim();
        kind = KINDS[Math.max(0, kindCombo.getSelectionIndex())];
        super.okPressed();
    }

    /** The entered feature name (trimmed); valid only after OK. */
    public String feature() {
        return feature;
    }

    /** The chosen convergence kind; valid only after OK. */
    public RegisterJoin kind() {
        return kind;
    }

    private static int indexOf(RegisterJoin kind) {
        for (int i = 0; i < KINDS.length; i++) {
            if (KINDS[i] == kind) {
                return i;
            }
        }
        return 0;
    }
}
