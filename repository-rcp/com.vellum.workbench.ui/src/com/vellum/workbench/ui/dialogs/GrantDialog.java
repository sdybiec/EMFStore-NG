package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.security.Role;
import org.eclipse.jface.dialogs.TitleAreaDialog;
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
 * Collects a user and role for the Permissions view's Grant / Change-Role actions (M8; drill-down
 * {@code vellum-rcp-permissions.md}). Input only — the last-admin invariant is enforced by the
 * {@link com.humanfactor.emf.repository.clientkit.acl.PermissionsModel} before the change is sent. When changing an
 * existing grant the user field is read-only.
 */
public final class GrantDialog extends TitleAreaDialog {

    private final String heading;
    private final boolean userEditable;
    private Text userText;
    private Combo roleCombo;
    private String username;
    private Role role;

    public GrantDialog(Shell parentShell, String heading, String initialUser, Role initialRole, boolean userEditable) {
        super(parentShell);
        this.heading = heading;
        this.username = initialUser == null ? "" : initialUser;
        this.role = initialRole == null ? Role.READER : initialRole;
        this.userEditable = userEditable;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText(heading);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle(heading);
        setMessage("Choose a user and the role to grant.");
        Composite area = (Composite) super.createDialogArea(parent);

        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        new Label(form, SWT.NONE).setText("User:");
        userText = new Text(form, SWT.BORDER);
        userText.setText(username);
        userText.setEditable(userEditable);
        userText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        new Label(form, SWT.NONE).setText("Role:");
        roleCombo = new Combo(form, SWT.READ_ONLY | SWT.DROP_DOWN);
        for (Role value : Role.values()) {
            roleCombo.add(value.name());
        }
        roleCombo.setText(role.name());
        roleCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        return area;
    }

    @Override
    protected void okPressed() {
        String enteredUser = userText.getText().trim();
        if (enteredUser.isEmpty()) {
            setErrorMessage("User is required.");
            return;
        }
        username = enteredUser;
        role = Role.valueOf(roleCombo.getText());
        super.okPressed();
    }

    public String username() {
        return username;
    }

    public Role role() {
        return role;
    }
}
