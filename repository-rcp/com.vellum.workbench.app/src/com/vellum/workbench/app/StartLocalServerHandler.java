package com.vellum.workbench.app;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.vellum.workbench.ui.RepositoryConnector;
import com.vellum.workbench.ui.RepositorySession;
import com.vellum.workbench.ui.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.handlers.HandlerUtil;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;

/**
 * The Start Local Vellum action (M3; drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A): spins up the
 * bundled Local Vellum in a child JVM and connects the workbench to it as {@code admin} — so a first-run user gets a
 * working server without a terminal or the Connect dialog. The launch runs in a background {@link Job} (the M3
 * {@link LocalServerController} blocks polling {@code /readyz} until ready); on success it publishes the
 * {@link RepositorySession} exactly as the Connect flow does, lighting up the repository/history views.
 */
public final class StartLocalServerHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (LocalServer.isBusy()) {
            MessageDialog.openInformation(shell, "Local Vellum", "Local Vellum is already running.");
            return null;
        }

        // Reclaim any orphan from a previous session first, so Start doesn't spawn a second server alongside it (§A.10).
        new LocalServerReaper().reconcile();
        if (LocalServer.isBusy()) {
            return null; // reconcile adopted a running orphan — it is now the session's server
        }

        LocalServer.markStarting(); // disable Start for the duration of the launch (before /readyz is reached)
        breadcrumb("Start Local Vellum: launching the child JVM");
        Job job = Job.create("Starting Local Vellum", monitor -> {
            LocalServerController controller =
                    new LocalServerController(new ChildProcessServerLauncher(), ReadinessProbe.httpReadyz());
            boolean ready;
            try {
                ready = controller.start(LocalServerConfig.defaults("local"));
            } catch (RuntimeException failed) {
                controller.stop();
                LocalServer.clearStarting(); // re-enable Start; the launch failed
                String detail = describe(failed); // include the cause chain — the actionable message is the cause
                logError("Could not start Local Vellum: " + detail, failed); // also to the workspace .log
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Could not start Local Vellum.\n\n" + detail));
                return;
            }
            if (!ready) {
                LocalServer.clearStarting(); // re-enable Start; the launch did not become ready
                String logPath = ChildProcessServerLauncher.serverLogPath().toString();
                logError("Local Vellum did not become ready in time. See " + logPath, null);
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Local Vellum started but did not become ready in time.\n\n"
                                + "Check the server log for the cause:\n" + logPath));
                return;
            }
            LocalServer.set(controller);
            ServerInfo info = controller.serverInfo().orElseThrow();
            breadcrumb("Start Local Vellum: child ready on port " + info.port() + "; publishing session on the UI thread");
            report(() -> connect(info));
        });
        job.setUser(true);
        job.schedule();
        return null;
    }

    /** On the UI thread: connect (plaintext) to the freshly started local server as admin and publish the session. */
    private static void connect(ServerInfo info) {
        try {
            breadcrumb("Start Local Vellum: connecting (login) to localhost:" + info.port());
            RepositorySession session =
                    RepositoryConnector.connect(info.host(), info.port(), false, "admin", "admin");
            breadcrumb("Start Local Vellum: logged in; publishing session to the views");
            WorkbenchSession.setRepositorySession(session);
            breadcrumb("Start Local Vellum: session published; connect complete");
            MessageDialog.openInformation(activeShell(), "Local Vellum",
                    "Local Vellum is running on port " + info.port() + " — connected as admin.");
        } catch (RuntimeException failed) {
            MessageDialog.openError(activeShell(), "Local Vellum",
                    "Local Vellum started but the workbench could not connect.\n\n" + failed.getMessage());
        }
    }

    /**
     * The failure and its cause chain as readable text. The launch wraps the actionable message (e.g. "No Vellum
     * server dist found…") as the <em>cause</em> of a generic "failed to launch" exception, so showing only the top
     * message hides the useful part — this unrolls the whole chain.
     */
    private static String describe(Throwable failed) {
        StringBuilder text = new StringBuilder();
        Throwable current = failed;
        for (int depth = 0; current != null && depth < 8; depth++) {
            if (text.length() > 0) {
                text.append("\n  caused by: ");
            }
            String message = current.getMessage();
            text.append(message != null ? message : current.getClass().getSimpleName());
            if (current.getCause() == current) {
                break; // guard against a self-referential cause
            }
            current = current.getCause();
        }
        return text.toString();
    }

    /**
     * Record a step of the start→connect sequence in the workbench {@code .log} (INFO) and on stderr, so an abrupt
     * workbench exit during Start leaves a trail: the last breadcrumb before termination names where it died. Each
     * Equinox log entry is flushed, so even a hard exit right after keeps the line. Purely diagnostic.
     */
    private static void breadcrumb(String message) {
        System.err.println("[vellum] " + message);
        Bundle bundle = FrameworkUtil.getBundle(StartLocalServerHandler.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(IStatus.INFO, bundle.getSymbolicName(), message));
        }
    }

    /** Record a start-up failure in the workbench's {@code .log} so it is diagnosable after the dialog is dismissed. */
    private static void logError(String message, Throwable error) {
        Bundle bundle = FrameworkUtil.getBundle(StartLocalServerHandler.class);
        if (bundle != null) {
            Platform.getLog(bundle).log(new Status(IStatus.ERROR, bundle.getSymbolicName(), message, error));
        }
    }

    private static void report(Runnable onUi) {
        Display.getDefault().asyncExec(onUi);
    }

    private static Shell activeShell() {
        var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        return window == null ? null : window.getShell();
    }
}
