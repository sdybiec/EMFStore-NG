package com.vellum.workbench.dev;

import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.vellum.workbench.ui.actions.BackgroundWork;
import com.vellum.workbench.ui.session.OperatorEndpoints;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.widgets.Shell;

/**
 * A single operator sign-in shared across the workbench's operator views (Server Status, User Management), so an
 * operator authenticates once and both views light up. Holds the authenticated {@link AdminHttpClient} bound to the
 * <em>admin</em> base URI ({@link OperatorEndpoints} — a different port from the repository connection), the
 * operator's name, and the repository connection it belongs to. Views register a {@link #addListener listener} to
 * re-render when the sign-in state changes (including when the <em>other</em> view signs in or out).
 *
 * <p>The session is scoped to one repository connection: if the workbench disconnects or switches servers,
 * {@link #reconcile()} drops it so a stale admin client is never used.
 */
public final class OperatorSession {

    private static final OperatorSession INSTANCE = new OperatorSession();

    public static OperatorSession get() {
        return INSTANCE;
    }

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile AdminHttpClient client;
    private volatile String operatorName;
    private volatile URI repositoryBase;

    private OperatorSession() {
    }

    public boolean isSignedIn() {
        return client != null && stillCurrent();
    }

    public AdminHttpClient client() {
        return client;
    }

    public String operatorName() {
        return operatorName;
    }

    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    /** True while the workbench is still connected to the same repository this operator session signed in against. */
    private boolean stillCurrent() {
        RepositorySession session = WorkbenchSession.repositorySession();
        return session != null && session.client().baseUri().equals(repositoryBase);
    }

    /** Drops the operator session if the workbench disconnected or switched servers; returns the resulting live state. */
    public boolean reconcile() {
        if (client != null && !stillCurrent()) {
            signOut();
        }
        return isSignedIn();
    }

    /** Prompts for operator credentials + the admin URL, signs in, and notifies listeners. Returns true on success. */
    public boolean signIn(Shell shell) {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session == null) {
            MessageDialog.openInformation(shell, "Operator sign-in", "Connect to a server first.");
            return false;
        }
        URI repoBase = session.client().baseUri();
        OperatorSignInDialog dialog =
                new OperatorSignInDialog(shell, OperatorEndpoints.adminBaseFor(repoBase).toString());
        if (dialog.open() != Window.OK) {
            return false;
        }
        try {
            AdminHttpClient admin =
                    new AdminHttpClient(URI.create(dialog.adminUrl()), HttpClient.newHttpClient());
            // Off the display thread: an operator login is a round trip to an admin port that may not be
            // listening at all. The dialog above and the listeners below stay here.
            String sessionId = BackgroundWork.run(shell, "Signing in as " + dialog.username() + "…",
                    () -> admin.login(dialog.username(), dialog.password()));
            client = admin.useSession(sessionId);
            operatorName = dialog.username();
            repositoryBase = repoBase;
            fire();
            return true;
        } catch (RuntimeException failed) {
            signOut();
            MessageDialog.openError(shell, "Operator sign-in failed",
                    "Could not sign in as an operator at " + dialog.adminUrl() + ".\n\n" + failed.getMessage());
            return false;
        }
    }

    public void signOut() {
        client = null;
        operatorName = null;
        repositoryBase = null;
        fire();
    }

    private void fire() {
        for (Runnable listener : listeners) {
            listener.run();
        }
    }
}
