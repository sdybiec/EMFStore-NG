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

    @Override
    public Object execute(ExecutionEvent event) {
        Shell shell = HandlerUtil.getActiveShell(event);
        if (LocalServer.isRunning()) {
            MessageDialog.openInformation(shell, "Local Vellum", "Local Vellum is already running.");
            return null;
        }

        Job job = Job.create("Starting Local Vellum", monitor -> {
            LocalServerController controller =
                    new LocalServerController(new ChildProcessServerLauncher(), ReadinessProbe.httpReadyz());
            boolean ready;
            try {
                ready = controller.start(LocalServerConfig.defaults("local"));
            } catch (RuntimeException failed) {
                controller.stop();
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Could not start Local Vellum.\n\n" + failed.getMessage()));
                return;
            }
            if (!ready) {
                report(() -> MessageDialog.openError(activeShell(), "Local Vellum",
                        "Local Vellum did not become ready in time."));
                return;
            }
            LocalServer.set(controller);
            ServerInfo info = controller.serverInfo().orElseThrow();
            report(() -> connect(info));
        });
        job.setUser(true);
        job.schedule();
        return null;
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

    private static void report(Runnable onUi) {
        Display.getDefault().asyncExec(onUi);
    }

    private static Shell activeShell() {
        var window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        return window == null ? null : window.getShell();
    }
}
