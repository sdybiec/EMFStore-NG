package com.vellum.workbench.ui.handlers;

import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.dialogs.ChangePasswordDialog;
import com.vellum.workbench.ui.session.OperatorEndpoints;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.http.HttpClient;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Self-service "Change Password…" action (spec §13): changes the signed-in user's own Vellum local-provider password
 * via {@link AdminHttpClient#changeOwnPassword}. The server verifies the current password, enforces the password
 * policy, and revokes every session for the user — so a successful change signs them out everywhere and they
 * reconnect with the new password. Only meaningful for the {@code local} provider; with LDAP/JWT the password lives at
 * the identity provider and the server rejects the change, which is surfaced here as an error.
 */
public final class ChangePasswordHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Change Password", "Connect to a server first.");
            return null;
        }
        String username = session.connection().session().map(UserSession::username).orElse(null);
        if (username == null) {
            MessageDialog.openInformation(shell, "Change Password", "Sign in to a server first.");
            return null;
        }

        ChangePasswordDialog dialog = new ChangePasswordDialog(shell, username);
        if (dialog.open() != Window.OK) {
            return null;
        }
        try {
            // Off the display thread: two round trips, to a host that may not answer. The dialogs on either side
            // of this stay here — only the waiting moves.
            BackgroundWork.run(shell, "Changing your password…", () -> {
                // The self-password endpoint lives on the admin surface (a separate port from the repository
                // connection).
                AdminHttpClient admin = new AdminHttpClient(
                        OperatorEndpoints.adminBaseFor(session.client().baseUri()), HttpClient.newHttpClient());
                // Re-authenticate as the user; this also verifies the current password before we send the change.
                String sessionId = admin.login(username, dialog.currentPassword());
                admin.useSession(sessionId).changeOwnPassword(dialog.currentPassword(), dialog.newPassword());
            });
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Change Password",
                    "Could not change your password.\n\n" + failed.getMessage());
            return null;
        }
        MessageDialog.openInformation(shell, "Change Password",
                "Your password has been changed. You have been signed out of all sessions — "
                        + "please reconnect with your new password.");
        return null;
    }
}
