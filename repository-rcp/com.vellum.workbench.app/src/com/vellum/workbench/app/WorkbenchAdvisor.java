package com.vellum.workbench.app;

import com.vellum.workbench.ui.WorkbenchBootstrap;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.ui.application.IWorkbenchConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * Configures the workbench lifecycle (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5, §8): the initial
 * perspective, save-and-restore, and — at {@link #postStartup()} — bringing up the SDK-backed workbench state and
 * services through the shared {@link WorkbenchBootstrap} (the full profile), then the app-only steps the shell does
 * not share: reclaiming a leaked Local Vellum and the start-up connect/local-server logic.
 */
public final class WorkbenchAdvisor extends org.eclipse.ui.application.WorkbenchAdvisor {

    public static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

    /** Every capability — the full Vellum Workbench profile; shared with the minimal shell's lighter subset. */
    private final WorkbenchBootstrap bootstrap = WorkbenchBootstrap.full();

    @Override
    public String getInitialWindowPerspectiveId() {
        return MODELING_PERSPECTIVE_ID;
    }

    @Override
    public void initialize(IWorkbenchConfigurer configurer) {
        super.initialize(configurer);
        configurer.setSaveAndRestore(true);
    }

    @Override
    public WorkbenchWindowAdvisor createWorkbenchWindowAdvisor(IWorkbenchWindowConfigurer configurer) {
        return new VellumWorkbenchWindowAdvisor(configurer);
    }

    @Override
    public void postStartup() {
        // Shared with the minimal shell: restore/publish the workspace and start the background services (auto-update,
        // sync engine, presence, join-diagnostics). The full app enables every capability.
        bootstrap.start();

        // Reclaim a bundled Local Vellum that a previous session left running (crash / SIGKILL) — §A.10 — and then
        // apply the start-up connection preferences, which have to come after it. Silent: reap an ephemeral orphan
        // (or adopt a persistent one), else clear a stale record; outcome goes to the .log. App-only: the Local
        // Vellum lifecycle lives in this bundle, not in the shared bootstrap.
        //
        // ON A JOB, AND THAT IS THE WHOLE POINT. Both halves blocked the splash: reconcile probes /readyz, waits up
        // to five seconds on a graceful stop and may reconnect, which is what put postStartup on
        // display-thread-transport-calls.txt. They stay in ONE job rather than two because the second half reads
        // the state the first half writes — isBusy is true only if reconcile adopted — so splitting them would
        // reintroduce the race the inline ordering existed to avoid.
        Job reclaimThenConnect = Job.create("Reclaiming Local Vellum and applying start-up preferences", monitor -> {
            new LocalServerReaper().reconcile();

            // Start-up connection preferences (Vellum ▸ Local Vellum / Connection). Best-effort — a failure here
            // must never block the workbench from opening. "Start Local Vellum on launch" wins over "reconnect",
            // since both would publish a session; when neither is set the workbench opens disconnected as before.
            try {
                if (VellumPreferences.isLocalAutoStart() && !LocalServer.isBusy()) {
                    StartLocalServerHandler.startLocalServer();
                } else if (VellumPreferences.isAutoReconnect()) {
                    reconnectFromPreferences();
                }
            } catch (RuntimeException startupConnectFailed) {
                // leave the workbench disconnected; the user can Connect / Start Local Vellum manually
            }
        });
        reclaimThenConnect.schedule();
    }

    /**
     * Reconnect to the last server from {@link VellumPreferences} using the password remembered in secure storage
     * (only meaningful when the user opted into {@link VellumPreferences#REMEMBER_PASSWORD}). Runs the login off the UI
     * thread and publishes the session; silently does nothing if no password is stored.
     */
    private static void reconnectFromPreferences() {
        String host = VellumPreferences.getHost();
        int port = VellumPreferences.getPort();
        boolean tls = VellumPreferences.isTls();
        String user = VellumPreferences.getUser();
        String password = com.vellum.rcp.platform.EquinoxSecureCredentialStore.get().loadPassword(host, port, user);
        if (host == null || host.isBlank() || password == null) {
            return; // nothing remembered to reconnect with
        }
        if (!com.vellum.rcp.ui.PlaintextConnectionGuard.permitUnattended(host, tls,
                com.vellum.rcp.ui.PlaintextPolicy.from(com.vellum.workbench.ui.preferences.VellumPreferences.getPlaintextPolicy()))) {
            return; // plaintext policy refuses sending the password in cleartext to a remote host, unattended
        }
        org.eclipse.core.runtime.jobs.Job job = org.eclipse.core.runtime.jobs.Job.create("Reconnecting to Vellum",
                monitor -> {
                    try {
                        var session = com.vellum.workbench.ui.session.RepositoryConnector.connect(
                                host, port, tls, user, password);
                        org.eclipse.swt.widgets.Display.getDefault().asyncExec(
                                () -> WorkbenchSession.setRepositorySession(session));
                    } catch (RuntimeException offlineOrRejected) {
                        // start-up reconnect is best-effort: stay disconnected, no error popup at launch
                    }
                });
        job.schedule();
    }

    @Override
    public boolean preShutdown() {
        // Shared with the minimal shell: stop the started services, then persist the workspace.
        bootstrap.stop();
        LocalServer.stopIfRunning(); // app-only: don't leak the bundled Local Vellum child JVM past the workbench
        return true;
    }
}
