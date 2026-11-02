package com.vellum.workbench.app;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.clientkit.server.LocalServerConfig;
import com.humanfactor.emf.repository.clientkit.server.LocalServerController;
import com.humanfactor.emf.repository.clientkit.server.ReadinessProbe;
import com.vellum.workbench.ui.logging.PlatformLog;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * The Start Local Vellum action (M3; drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A): spins up the
 * bundled Local Vellum in a child JVM and connects the workbench to it as {@code admin} — so a first-run user gets a
 * working server without a terminal or the Connect dialog. The launch runs in a background {@link Job} (the M3
 * {@link LocalServerController} blocks polling {@code /readyz} until ready); on success it publishes the
 * {@link RepositorySession} exactly as the Connect flow does, lighting up the repository/history views.
 */
public final class StartLocalServerHandler extends AbstractHandler {

    private static final PlatformLog LOG = PlatformLog.forClass(StartLocalServerHandler.class); // ADR 0010: OSGi Log Service

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (LocalServer.isBusy()) {
            MessageDialog.openInformation(shell, "Local Vellum", "Local Vellum is already running.");
            return null;
        }
        startLocalServer();
        return null;
    }

    /**
     * Launch the bundled Local Vellum and connect as admin, off the UI thread. Shared by the interactive Start action
     * and the "start on launch" preference ({@link WorkbenchAdvisor#postStartup}). Reclaims an orphan first, then no-ops
     * if a server is already running; all user feedback is via async dialogs, so this is safe to call with no active
     * shell (e.g. during start-up).
     *
     * <p><b>Returns immediately.</b> Everything past {@code markStarting} happens on the job, the reclaim included,
     * so this is safe to call from the display thread and does nothing blocking there. A caller that needs to know
     * the outcome watches {@link LocalServer} through {@link LocalServer#addListener}, as the source provider does;
     * there is no return value to wait for and never was.
     */
    static void startLocalServer() {
        LocalServer.markStarting(); // disable Start for the duration of the launch (before /readyz is reached)
        Job job = Job.create("Starting Local Vellum", monitor -> {
            // Reclaim any orphan from a previous session first, so Start doesn't spawn a second server alongside
            // it (§A.10). THIS USED TO RUN ON THE CALLING THREAD, which is what put execute() on
            // display-thread-transport-calls.txt: reconcile probes /readyz, waits up to five seconds on a
            // graceful stop, and may reconnect. Inside the job the ordering is unchanged — reconcile still
            // happens before any launch — and the freeze is gone.
            new LocalServerReaper().reconcile();
            if (LocalServer.isRunning()) {
                // reconcile adopted a running orphan — it is now the session's server, and LocalServer.set has
                // already cleared the starting flag this method raised.
                return;
            }

            LocalServerController controller =
                    new LocalServerController(new ChildProcessServerLauncher(), ReadinessProbe.httpReadyz());
            boolean ready;
            try {
                ready = controller.start(LocalServerConfig.defaults("local"));
            } catch (RuntimeException failed) {
                controller.stop();
                LocalServer.clearStarting(); // re-enable Start; the launch failed
                String detail = describe(failed); // include the cause chain — the actionable message is the cause
                LOG.error("Could not start Local Vellum: " + detail, failed); // also to the workspace .log
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Could not start Local Vellum.\n\n" + detail));
                return;
            }
            if (!ready) {
                LocalServer.clearStarting(); // re-enable Start; the launch did not become ready
                String logPath = ChildProcessServerLauncher.serverLogPath().toString();
                LOG.error("Local Vellum did not become ready in time. See " + logPath);
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Local Vellum started but did not become ready in time.\n\n"
                                + "Check the server log for the cause:\n" + logPath));
                return;
            }
            LocalServer.set(controller);
            ServerInfo info = controller.serverInfo().orElseThrow();
            report(() -> connect(info));
        });
        job.setUser(true);
        job.schedule();
    }

    /** On the UI thread: connect (plaintext) to the freshly started local server as admin and publish the session. */
    private static void connect(ServerInfo info) {
        try {
            RepositorySession session =
                    RepositoryConnector.connect(info.host(), info.port(), false, "admin", "admin");
            WorkbenchSession.setRepositorySession(session);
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

    private static void report(Runnable onUi) {
        Display.getDefault().asyncExec(onUi);
    }

    private static Shell activeShell() {
        var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        return window == null ? null : window.getShell();
    }
}
