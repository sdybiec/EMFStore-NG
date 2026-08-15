package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.api.admin.UserAccount;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.http.HttpClient;
import java.util.List;
import java.util.function.Function;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.part.ViewPart;

/**
 * The User Management view: an operator-gated panel over the {@code local} provider's user lifecycle
 * ({@code AdminHttpClient} — {@code listUsers} / {@code createUser} / {@code resetUserPassword} /
 * {@code setUserEnabled} / {@code deleteUser}). It brings the provisioning/deprovisioning that previously lived only
 * on the admin HTTP surface (see {@code docs/user-lifecycle.md}) into the workbench, behind the same operator sign-in
 * the Server Status view uses.
 *
 * <p>Applies only to the {@code local} auth provider — with {@code ldap}/{@code oidc} the identities live in the
 * directory/IdP and the server rejects these calls, surfaced here as an error. Like the Server Status view, admin
 * calls run synchronously on the UI thread (short operator requests to a nearby server); moving them onto a
 * {@code Job} is a natural follow-up. Every mutation revokes the affected user's sessions server-side, so the list is
 * always re-read afterwards.
 */
public final class UserManagementView extends ViewPart {

    public static final String ID = "com.vellum.workbench.dev.userManagement";

    private Label header;
    private Composite bar;
    private TableViewer viewer;
    private Button signIn;
    private Button refresh;
    private Button create;
    private Button reset;
    private Button toggle;
    private Button delete;

    private AdminHttpClient operator; // non-null once an operator has signed in
    private String operatorName;

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(1, false));

        header = new Label(parent, SWT.WRAP);
        header.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        bar = new Composite(parent, SWT.NONE);
        bar.setLayout(new GridLayout(6, false));
        signIn = button("Sign in as operator…", this::signInAsOperator);
        refresh = button("Refresh", this::refresh);
        create = button("Create…", this::createUser);
        reset = button("Reset password…", this::resetPassword);
        toggle = button("Enable / Disable", this::toggleEnabled);
        delete = button("Delete…", this::deleteUser);

        viewer = new TableViewer(parent, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE);
        Table table = viewer.getTable();
        table.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        column("User", 240, u -> u.username());
        column("Status", 120, u -> u.enabled() ? "Enabled" : "Disabled");
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        viewer.addSelectionChangedListener(e -> updateButtons());

        render();
    }

    private Button button(String text, Runnable action) {
        Button b = new Button(bar, SWT.PUSH);
        b.setText(text);
        b.addListener(SWT.Selection, e -> action.run());
        return b;
    }

    private void column(String title, int width, Function<UserAccount, String> text) {
        TableViewerColumn col = new TableViewerColumn(viewer, SWT.NONE);
        col.getColumn().setText(title);
        col.getColumn().setWidth(width);
        col.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof UserAccount u ? text.apply(u) : "";
            }
        });
    }

    private UserAccount selected() {
        return viewer.getStructuredSelection().getFirstElement() instanceof UserAccount u ? u : null;
    }

    // ---- actions ----

    private void signInAsOperator() {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            info("Connect to a server first.");
            return;
        }
        OperatorSignInDialog dialog = new OperatorSignInDialog(getSite().getShell());
        if (dialog.open() != Window.OK) {
            return;
        }
        try {
            AdminHttpClient admin = new AdminHttpClient(session.client().baseUri(), HttpClient.newHttpClient());
            String sessionId = admin.login(dialog.username(), dialog.password());
            operator = admin.useSession(sessionId);
            operatorName = dialog.username();
        } catch (RuntimeException failed) {
            operator = null;
            operatorName = null;
            error("Operator sign-in failed", failed);
        }
        refresh();
    }

    private void refresh() {
        if (operator == null) {
            viewer.setInput(List.of());
            render();
            return;
        }
        try {
            viewer.setInput(operator.listUsers());
        } catch (RuntimeException failed) {
            viewer.setInput(List.of());
            error("Could not list users", failed);
        }
        render();
    }

    private void createUser() {
        if (!ensureOperator()) {
            return;
        }
        UserCredentialsDialog dialog = new UserCredentialsDialog(getSite().getShell(),
                "Create User", true, "Create a local user with an initial password.");
        if (dialog.open() != Window.OK) {
            return;
        }
        run(() -> operator.createUser(dialog.username(), dialog.password()), "Could not create the user");
    }

    private void resetPassword() {
        UserAccount user = selected();
        if (!ensureOperator() || user == null) {
            return;
        }
        UserCredentialsDialog dialog = new UserCredentialsDialog(getSite().getShell(), "Reset Password", false,
                "Set a new password for '" + user.username() + "'. This signs the user out of all sessions.");
        if (dialog.open() != Window.OK) {
            return;
        }
        run(() -> operator.resetUserPassword(user.username(), dialog.password()), "Could not reset the password");
    }

    private void toggleEnabled() {
        UserAccount user = selected();
        if (!ensureOperator() || user == null) {
            return;
        }
        run(() -> operator.setUserEnabled(user.username(), !user.enabled()), "Could not change the account status");
    }

    private void deleteUser() {
        UserAccount user = selected();
        if (!ensureOperator() || user == null) {
            return;
        }
        boolean self = user.username().equals(operatorName);
        String warning = "Delete user '" + user.username() + "'? This removes the credential and signs the user out "
                + "of all sessions." + (self ? "\n\nThis is the account you are signed in as." : "");
        if (!MessageDialog.openConfirm(getSite().getShell(), "Delete User", warning)) {
            return;
        }
        run(() -> operator.deleteUser(user.username()), "Could not delete the user");
    }

    private boolean ensureOperator() {
        if (operator == null) {
            info("Sign in as an operator first.");
            return false;
        }
        return true;
    }

    /** Runs one admin mutation, reports any failure, and always re-reads the list (mutations revoke sessions server-side). */
    private void run(Runnable adminCall, String errorTitle) {
        try {
            adminCall.run();
        } catch (RuntimeException failed) {
            error(errorTitle, failed);
        }
        refresh();
    }

    // ---- rendering ----

    private void render() {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            operator = null;
            operatorName = null;
            header.setText("Connect to a server, then sign in as an operator to manage local users.");
        } else if (operator == null) {
            header.setText("Connected to " + session.client().baseUri()
                    + " — sign in as an operator to manage local users. (Local Vellum accepts admin / admin.)");
        } else {
            header.setText("Signed in as operator '" + operatorName + "' on " + session.client().baseUri()
                    + ". User management applies to the 'local' auth provider.");
        }
        header.getParent().layout();
        updateButtons();
    }

    private void updateButtons() {
        boolean connected = WorkbenchSession.repositorySession() != null;
        boolean op = operator != null;
        UserAccount user = op ? selected() : null;
        boolean sel = user != null;
        signIn.setEnabled(connected);
        refresh.setEnabled(op);
        create.setEnabled(op);
        reset.setEnabled(sel);
        toggle.setEnabled(sel);
        delete.setEnabled(sel);
        toggle.setText(sel ? (user.enabled() ? "Disable" : "Enable") : "Enable / Disable");
        bar.layout();
    }

    private void info(String message) {
        MessageDialog.openInformation(getSite().getShell(), "User Management", message);
    }

    private void error(String title, RuntimeException failed) {
        MessageDialog.openError(getSite().getShell(), title, title + ".\n\n" + failed.getMessage());
    }

    @Override
    public void setFocus() {
        if (viewer != null && !viewer.getControl().isDisposed()) {
            viewer.getControl().setFocus();
        }
    }
}
