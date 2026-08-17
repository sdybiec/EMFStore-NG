package com.vellum.workbench.ui.dialogs;

import com.vellum.workbench.ui.handlers.ConnectHandler;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.EquinoxSecureCredentialStore;
import com.vellum.workbench.ui.session.RepositoryConnector;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * Collects the server address and credentials for the Connect action (M4; drill-down
 * {@code vellum-rcp-share-checkout.md} §7). Input only — it validates host/port and hands the values to
 * {@link ConnectHandler}, which performs the actual login through {@link RepositoryConnector}. Fields prefill from
 * {@link VellumPreferences} (defaulting to the bundled Local Vellum — {@code localhost:8080}, {@code admin}) and a
 * successful entry writes those values back, so the next Connect remembers the last server.
 */
public final class ConnectDialog extends TitleAreaDialog {

    private Text hostText;
    private Text portText;
    private Button tlsCheck;
    private Text userText;
    private Text passwordText;

    private String host;
    private int port;
    private boolean tls;
    private String user;
    private String password = "";

    public ConnectDialog(Shell parentShell) {
        super(parentShell);
        var prefs = VellumPreferences.store();
        host = prefs.getString(VellumPreferences.SERVER_HOST);
        port = prefs.getInt(VellumPreferences.SERVER_PORT);
        tls = prefs.getBoolean(VellumPreferences.SERVER_TLS);
        user = prefs.getString(VellumPreferences.SERVER_USER);
        if (VellumPreferences.isRememberPassword()) {
            String remembered = EquinoxSecureCredentialStore.get().loadPassword(host, port, user);
            if (remembered != null) {
                password = remembered; // prefilled from encrypted secure storage, never the plain preference file
            }
        }
    }

    /**
     * Prefills the dialog with a specific server's coordinates (P3 per-node Connect) rather than the last-used server
     * from preferences — used to re-connect a saved-but-disconnected server root without re-typing its address.
     */
    public ConnectDialog(Shell parentShell, String host, int port, boolean tls, String user) {
        this(parentShell);
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.user = user;
        this.password = "";
        if (VellumPreferences.isRememberPassword()) {
            String remembered = EquinoxSecureCredentialStore.get().loadPassword(host, port, user);
            if (remembered != null) {
                this.password = remembered;
            }
        }
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Connect to Vellum Server");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        setTitle("Connect to a Vellum Server");
        setMessage("Enter the server address and your credentials.");
        Composite area = (Composite) super.createDialogArea(parent);

        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        hostText = labeledText(form, "Host:", host, SWT.NONE);
        portText = labeledText(form, "Port:", Integer.toString(port), SWT.NONE);

        new Label(form, SWT.NONE).setText("Use TLS (https):");
        tlsCheck = new Button(form, SWT.CHECK);
        tlsCheck.setSelection(tls);

        userText = labeledText(form, "User:", user, SWT.NONE);
        passwordText = labeledText(form, "Password:", password, SWT.PASSWORD);

        return area;
    }

    private static Text labeledText(Composite parent, String label, String value, int style) {
        new Label(parent, SWT.NONE).setText(label);
        Text text = new Text(parent, SWT.BORDER | style);
        text.setText(value == null ? "" : value);
        text.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        return text;
    }

    @Override
    protected void okPressed() {
        String enteredHost = hostText.getText().trim();
        if (enteredHost.isEmpty()) {
            setErrorMessage("Host is required.");
            return;
        }
        int enteredPort;
        try {
            enteredPort = Integer.parseInt(portText.getText().trim());
        } catch (NumberFormatException notANumber) {
            setErrorMessage("Port must be a number.");
            return;
        }
        if (enteredPort < 1 || enteredPort > 65_535) {
            setErrorMessage("Port must be between 1 and 65535.");
            return;
        }
        host = enteredHost;
        port = enteredPort;
        tls = tlsCheck.getSelection();
        user = userText.getText().trim();
        password = passwordText.getText();

        // Remember the server (not the password) so the next Connect prefills it.
        var prefs = VellumPreferences.store();
        prefs.setValue(VellumPreferences.SERVER_HOST, host);
        prefs.setValue(VellumPreferences.SERVER_PORT, port);
        prefs.setValue(VellumPreferences.SERVER_TLS, tls);
        prefs.setValue(VellumPreferences.SERVER_USER, user);

        super.okPressed();
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    public boolean tls() {
        return tls;
    }

    public String user() {
        return user;
    }

    public String password() {
        return password;
    }
}
