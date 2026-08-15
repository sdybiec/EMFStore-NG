package com.vellum.workbench.ui.dialogs;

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
 * Self-service change-password dialog for the caller's own Vellum local-provider account: current password, new
 * password, and a confirmation. Client-side it only checks that the two new entries match, are non-empty, and differ
 * from the current one — the server enforces the real policy (length floor, breach deny-list) and verifies the current
 * password, so this stays a thin input form and never second-guesses the server's rules.
 */
public final class ChangePasswordDialog extends TitleAreaDialog {

    private final String username;
    private Text currentText;
    private Text newText;
    private Text confirmText;

    private String currentPassword = "";
    private String newPassword = "";

    public ChangePasswordDialog(Shell shell, String username) {
        super(shell);
        this.username = username;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Change Password");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle("Change Password");
        setMessage(username == null ? "Change your Vellum password."
                : "Change the password for '" + username + "'.");
        Composite area = (Composite) super.createDialogArea(parent);

        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        currentText = labeledPassword(form, "Current password:");
        newText = labeledPassword(form, "New password:");
        confirmText = labeledPassword(form, "Confirm new password:");
        return area;
    }

    private static Text labeledPassword(Composite parent, String label) {
        new Label(parent, SWT.NONE).setText(label);
        Text text = new Text(parent, SWT.BORDER | SWT.PASSWORD);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return text;
    }

    @Override
    protected void okPressed() {
        String current = currentText.getText();
        String next = newText.getText();
        String confirm = confirmText.getText();
        if (current.isEmpty()) {
            setErrorMessage("Enter your current password.");
            return;
        }
        if (next.isEmpty()) {
            setErrorMessage("Enter a new password.");
            return;
        }
        if (!next.equals(confirm)) {
            setErrorMessage("The new password and its confirmation do not match.");
            return;
        }
        if (next.equals(current)) {
            setErrorMessage("The new password must differ from the current one.");
            return;
        }
        currentPassword = current;
        newPassword = next;
        super.okPressed();
    }

    public String currentPassword() {
        return currentPassword;
    }

    public String newPassword() {
        return newPassword;
    }
}
