package com.vellum.workbench.ui.handlers;

import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.rcp.ui.PlaintextPolicy;
import com.vellum.workbench.ui.dialogs.ConnectDialog;
import com.vellum.workbench.ui.logging.FailureText;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.rcp.platform.EquinoxSecureCredentialStore;
import com.vellum.rcp.ui.PlaintextConnectionGuard;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.SavedServer;
import com.vellum.workbench.ui.session.SavedServerRegistry;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Connect action (M4): opens the {@link ConnectDialog}, logs in through {@link RepositoryConnector}, and
 * publishes the resulting {@link RepositorySession} to {@link WorkbenchSession} — which lights up the Model
 * Repositories and History Browser views. A failed login is reported and leaves the session unchanged.
 *
 * <p>The login runs on the UI thread for simplicity; a long or unreachable host will block briefly. Moving it onto a
 * {@code Job} with a progress monitor is a natural follow-up once cancellation matters.
 */
public final class ConnectHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        connectFrom(shell, new ConnectDialog(shell));
        return null;
    }

    /**
     * Opens the given (possibly prefilled) connect dialog and, on OK, logs in, publishes the session as a new server
     * root (P1), and saves the server to the registry (P3) so it stays listed and can be re-connected. Shared by the
     * global Connect and the per-node Connect ({@link ConnectServerHandler}).
     */
    static void connectFrom(Shell shell, ConnectDialog dialog) {
        if (dialog.open() != Window.OK) {
            return;
        }
        // Refuse or confirm sending the password in cleartext to a remote host, per the user's plaintext policy.
        if (!PlaintextConnectionGuard.permitInteractive(shell, dialog.host(), dialog.tls(),
                PlaintextPolicy.from(VellumPreferences.getPlaintextPolicy()))) {
            return;
        }
        try {
            // Off the display thread, and this is the one with the longest wait of any: Connect logs in and then
            // probes /readyz, so a host that is down pays the connect timeout twice before anything is reported.
            // Only the connect moves. Everything below it is local — publishing the session, saving the server
            // definition, storing the password — and publishing a session repaints the views, which is this
            // thread's work.
            RepositorySession session = BackgroundWork.run(shell,
                    "Connecting to " + dialog.host() + ":" + dialog.port() + "…",
                    () -> RepositoryConnector.connect(
                            dialog.host(), dialog.port(), dialog.tls(), dialog.user(), dialog.password()));
            // Append this server as an additional root (P1 multi-server) rather than replacing the current one, so
            // connecting to a second server keeps the first. The newly connected server becomes the active session.
            WorkbenchSession.addRepositorySession(session);
            // Save the server definition (P3) so its root survives Disconnect and restarts and can be re-connected.
            SavedServerRegistry.upsert(new SavedServer(dialog.host(), dialog.port(), dialog.tls(), dialog.user()));
            // Only remember a password that actually logged in, and only when the user opted in; otherwise forget it.
            EquinoxSecureCredentialStore credentials = EquinoxSecureCredentialStore.get();
            if (VellumPreferences.isRememberPassword()) {
                credentials.rememberPassword(dialog.host(), dialog.port(), dialog.user(), dialog.password());
            } else {
                credentials.forgetPassword(dialog.host(), dialog.port(), dialog.user());
            }
        } catch (RuntimeException failed) {
            LOG.warn("Could not connect to " + dialog.host() + ":" + dialog.port() + " as " + dialog.user(), failed);
            MessageDialog.openError(shell, "Connection failed",
                    "Could not connect to " + dialog.host() + ":" + dialog.port()
                            + " as " + dialog.user() + ".\n\n" + FailureText.withCauses(failed));
        }
    }

    /** The full exception goes here, so a failed connect leaves its cause in the workbench log, not only a dialog. */
    private static final PlatformLog LOG = PlatformLog.forClass(ConnectHandler.class);
}
