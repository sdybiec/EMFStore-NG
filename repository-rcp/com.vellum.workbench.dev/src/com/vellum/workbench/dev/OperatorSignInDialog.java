package com.vellum.workbench.dev;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * A minimal operator credentials prompt for the Server Status view (M10; drill-down
 * {@code vellum-rcp-developer-perspective.md} §4). The developer supplies operator credentials to unlock the
 * read-only node-readiness / quota / audit surface; the password field is masked. The username and password default
 * to {@code admin}/{@code admin} because the bundled Local Vellum ships that operator for the trial — a remote server
 * simply takes real operator credentials. No credentials are stored: the caller uses them once to mint a session.
 */
final class OperatorSignInDialog extends Dialog {

    private Text adminUrlField;
    private Text usernameField;
    private Text passwordField;
    private String adminUrl;
    private String username = "admin";
    private String password = "admin";

    OperatorSignInDialog(Shell parent, String adminUrl) {
        super(parent);
        this.adminUrl = adminUrl;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Operator sign-in");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        new Label(form, SWT.NONE).setText("Admin URL:");
        adminUrlField = new Text(form, SWT.BORDER);
        adminUrlField.setText(adminUrl == null ? "" : adminUrl);
        adminUrlField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        new Label(form, SWT.NONE).setText("Operator user:");
        usernameField = new Text(form, SWT.BORDER);
        usernameField.setText(username);
        usernameField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        new Label(form, SWT.NONE).setText("Password:");
        passwordField = new Text(form, SWT.BORDER | SWT.PASSWORD);
        passwordField.setText(password);
        passwordField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        return area;
    }

    @Override
    protected void okPressed() {
        adminUrl = adminUrlField.getText().trim();
        username = usernameField.getText();
        password = passwordField.getText();
        super.okPressed();
    }

    String adminUrl() {
        return adminUrl;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, "Sign in", true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }

    String username() {
        return username;
    }

    String password() {
        return password;
    }
}
