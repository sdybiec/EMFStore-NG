package com.vellum.workbench.app;

import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.vellum.workbench.ui.services.AutoUpdateService;
import com.vellum.workbench.ui.services.JoinDiagnosticsAutoReveal;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.State;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;
import java.io.File;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.URIUtil;
import org.eclipse.ui.application.IWorkbenchConfigurer;
import org.eclipse.ui.application.IWorkbenchWindowConfigurer;
import org.eclipse.ui.application.WorkbenchWindowAdvisor;

/**
 * Configures the workbench lifecycle (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §5, §8): the initial
 * perspective, save-and-restore, and — at {@link #postStartup()} — restoring the SDK-backed
 * {@link WorkspaceModel} from the Eclipse instance area and publishing it to the UI layer.
 */
public final class WorkbenchAdvisor extends org.eclipse.ui.application.WorkbenchAdvisor {

    public static final String MODELING_PERSPECTIVE_ID = "com.vellum.workbench.app.perspective.modeling";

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
        WorkspaceModel model = WorkspaceModel.atRoot(instanceAreaRoot());
        model.restore();
        WorkbenchSession.setWorkspaceModel(model);

        // Realtime auto-update: apply the persisted toggle before watchers start, then reconcile the menu/toolbar
        // toggle's visible state to it.
        boolean realtime = VellumPreferences.store().getBoolean(VellumPreferences.REALTIME_ENABLED);
        AutoUpdateService.get().setEnabled(realtime);
        AutoUpdateService.get().start();
        syncRealtimeToggleState(realtime);

        // Offline-first sync engine (ADR 0006, Phase 3): the connectivity heartbeat + the reconnect outbox drain +
        // the per-project sync-status the Model Explorer badges read. Follows the session like the auto-updater.
        SyncEngineService.get().start();

        // Ephemeral presence (ADR 0006 §10.5 / presence-websocket-channel.md, Phase 5): the "also here" awareness the
        // Model Explorer paints. Feature-probes the server (WebSocket, opt-in) and shows nothing unless it is offered.
        PresenceService.get().start();

        // Surface the Join Diagnostics view the first time a declared feature-join misfires (ADR 0009 Tier A), so a
        // mis-declared convergence is noticed. Reveals once per episode, without stealing focus.
        JoinDiagnosticsAutoReveal.get().start();

        // Reclaim a bundled Local Vellum that a previous session left running (crash / SIGKILL) — §A.10. Silent:
        // reap an ephemeral orphan (or adopt a persistent one), else clear a stale record; outcome goes to the .log.
        new LocalServerReaper().reconcile();

        // Start-up connection preferences (Vellum ▸ Local Vellum / Connection). Best-effort — a failure here must never
        // block the workbench from opening. "Start Local Vellum on launch" wins over "reconnect", since both would
        // publish a session; when neither is set the workbench opens disconnected as before.
        try {
            if (VellumPreferences.isLocalAutoStart() && !LocalServer.isBusy()) {
                StartLocalServerHandler.startLocalServer();
            } else if (VellumPreferences.isAutoReconnect()) {
                reconnectFromPreferences();
            }
        } catch (RuntimeException startupConnectFailed) {
            // leave the workbench disconnected; the user can Connect / Start Local Vellum manually
        }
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
        String password = com.vellum.workbench.ui.session.EquinoxSecureCredentialStore.get().loadPassword(host, port, user);
        if (host == null || host.isBlank() || password == null) {
            return; // nothing remembered to reconnect with
        }
        if (!com.vellum.workbench.ui.session.PlaintextConnectionGuard.permitUnattended(host, tls)) {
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

    /** Reflect the persisted realtime preference on the toggle command so its checkbox/button matches at launch. */
    private static void syncRealtimeToggleState(boolean enabled) {
        ICommandService commands = PlatformUI.getWorkbench().getService(ICommandService.class);
        if (commands == null) {
            return;
        }
        Command command = commands.getCommand("com.vellum.workbench.ui.toggleRealtime");
        State state = command.getState("org.eclipse.ui.commands.toggleState");
        if (state != null) {
            state.setValue(enabled);
        }
    }

    @Override
    public boolean preShutdown() {
        AutoUpdateService.get().shutdown(); // stop the SSE watchers before the workbench and its display go away
        SyncEngineService.get().stop();     // stop the connectivity heartbeat + outbox drain thread
        PresenceService.get().shutdown();   // close the presence WebSockets (withdraws the local user everywhere)
        JoinDiagnosticsAutoReveal.get().shutdown(); // unsubscribe the misfire auto-reveal listener
        WorkspaceModel model = WorkbenchSession.workspaceModel();
        if (model != null && model.isLoaded()) {
            model.persist();
        }
        LocalServer.stopIfRunning(); // don't leak the bundled Local Vellum child JVM past the workbench
        return true;
    }

    /** The Eclipse instance area is the workbench's workspace root (drill-down §8). */
    private static Path instanceAreaRoot() {
        var location = Platform.getInstanceLocation();
        if (location != null && location.getURL() != null) {
            try {
                // The instance-area URL is a file: URL; convert URL → URI → File so a Windows path
                // ("/C:/…", a leading slash before the drive that Paths.get rejects) and encoded spaces
                // both resolve to a real filesystem path.
                File file = URIUtil.toFile(URIUtil.toURI(location.getURL()));
                if (file != null) {
                    return file.toPath();
                }
            } catch (URISyntaxException malformed) {
                // fall through to the user-home default
            }
        }
        return Paths.get(System.getProperty("user.home"), ".vellum-workbench", "workspace");
    }
}
