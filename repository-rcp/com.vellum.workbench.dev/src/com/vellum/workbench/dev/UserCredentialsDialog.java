package com.vellum.workbench.dev;

import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * A small prompt for the {@link UserManagementView}: a masked password, optionally preceded by a username. Used for
 * "create user" (username + password) and "reset password" (password only). The username defaults to the entered
 * value trimmed; the password is never trimmed. No credential is stored — the caller uses the values once to drive an
 * {@code AdminHttpClient} call, and the server enforces the actual password policy.
 */
final class UserCredentialsDialog extends TitleAreaDialog {

    private final String title;
    private final boolean withUsername;
    private final String message;

    private Text usernameField;
    private Text passwordField;
    private String username = "";
    private String password = "";

    UserCredentialsDialog(Shell parent, String title, boolean withUsername, String message) {
        super(parent);
        this.title = title;
        this.withUsername = withUsername;
        this.message = message;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText(title);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle(title);
        if (message != null) {
            setMessage(message);
        }
        Composite area = (Composite) super.createDialogArea(parent);

        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        if (withUsername) {
            new Label(form, SWT.NONE).setText("Username:");
            usernameField = new Text(form, SWT.BORDER);
            usernameField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        }
        new Label(form, SWT.NONE).setText("Password:");
        passwordField = new Text(form, SWT.BORDER | SWT.PASSWORD);
        passwordField.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return area;
    }

    @Override
    protected void okPressed() {
        if (withUsername) {
            username = usernameField.getText().trim();
            if (username.isEmpty()) {
                setErrorMessage("Enter a username.");
                return;
            }
        }
        password = passwordField.getText();
        if (password.isEmpty()) {
            setErrorMessage("Enter a password.");
            return;
        }
        super.okPressed();
    }

    String username() {
        return username;
    }

    String password() {
        return password;
    }
}
