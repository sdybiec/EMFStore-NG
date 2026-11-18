package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.services.AutoUpdateService;
import com.vellum.workbench.ui.services.JoinDiagnosticsAutoReveal;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SpeculationService;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumSet;
import java.util.Set;
import org.eclipse.core.commands.Command;
import org.eclipse.core.commands.State;
import org.eclipse.core.runtime.Platform;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.commands.ICommandService;

/**
 * The shared, host-neutral bootstrap for the SDK-backed workbench state and its background services, so the full Vellum
 * Workbench ({@code com.vellum.workbench.app}) and the minimal model-editor shell ({@code com.vellum.workbench.minimal})
 * bring the same machinery up (and down) through one code path instead of each advisor's {@code postStartup}/
 * {@code preShutdown} re-implementing it. Each host chooses a {@link Capability} set: the full app enables everything;
 * a lighter shell opts into a subset (e.g. just {@link Capability#WORKSPACE}).
 *
 * <p>Only the pieces that live in this ui bundle belong here — restoring/publishing the {@link WorkspaceView} and the
 * four singleton services ({@link AutoUpdateService}, {@link SyncEngineService}, {@link PresenceService},
 * {@link JoinDiagnosticsAutoReveal}). Host-specific steps stay in the host's advisor: the full app still runs the
 * Local Vellum reaper, the start-up connect/local-server logic, and {@code LocalServer.stopIfRunning()} around these
 * calls (those depend on the app bundle and are not shell concerns).
 *
 * <p>{@link #start()} and {@link #stop()} are symmetric: {@code stop()} tears down exactly the capabilities
 * {@code start()} brought up (services first, then persist the workspace), so an advisor that starts the bootstrap can
 * stop it with no bookkeeping of its own.
 */
public final class WorkbenchBootstrap {

    /** A unit of workbench machinery a host can opt into. */
    public enum Capability {
        /** Restore the SDK-backed {@link WorkspaceView} from the instance area, publish it, and persist it on stop. */
        WORKSPACE,
        /** Realtime SSE auto-update (applies the persisted toggle and reconciles the toggle command's state). */
        AUTO_UPDATE,
        /** The offline-first sync engine: connectivity heartbeat, reconnect outbox drain, per-project sync badges. */
        SYNC_ENGINE,
        /** Ephemeral "also here" presence over the (feature-probed, opt-in) presence WebSocket. */
        PRESENCE,
        /**
         * Speculative previews of peers' uncommitted edits over the (feature-probed, opt-in) speculation WebSocket.
         *
         * <p>Separate from {@link #PRESENCE} for the same reason the endpoint and the server flag are: this is the
         * channel that carries model content, and a host must be able to offer presence without it.
         */
        SPECULATION,
        /** Auto-reveal the Join Diagnostics view the first time a declared feature-join misfires. */
        JOIN_DIAGNOSTICS
    }

    private final Set<Capability> enabled;

    private WorkbenchBootstrap(Set<Capability> enabled) {
        this.enabled = enabled;
    }

    /** A bootstrap enabling exactly {@code capabilities}. */
    public static WorkbenchBootstrap of(Capability... capabilities) {
        return new WorkbenchBootstrap(capabilities.length == 0
                ? EnumSet.noneOf(Capability.class)
                : EnumSet.copyOf(Set.of(capabilities)));
    }

    /** A bootstrap enabling every capability — the full Vellum Workbench profile. */
    public static WorkbenchBootstrap full() {
        return new WorkbenchBootstrap(EnumSet.allOf(Capability.class));
    }

    /** Whether {@code capability} is enabled for this bootstrap. */
    public boolean has(Capability capability) {
        return enabled.contains(capability);
    }

    /**
     * Bring the enabled capabilities up: restore and publish the workspace, then start the enabled services. Call from
     * the host advisor's {@code postStartup()} before any host-specific steps (reaper, start-up connect). Ordering
     * matches the original app advisor: workspace first (so it is published before watchers start), then auto-update,
     * sync engine, presence, join-diagnostics.
     */
    public void start() {
        if (enabled.contains(Capability.WORKSPACE)) {
            WorkspaceView model = WorkspaceView.atRoot(instanceAreaRoot());
            // Whatever projection is installed when each space opens (WorkspaceProjections): the EMF bundle's, once
            // it has started; neutral before that.
            model.useProjection(com.vellum.workbench.ui.session.WorkspaceProjections.delegate());
            model.restore();
            WorkbenchSession.setWorkspaceView(model);
        }
        if (enabled.contains(Capability.AUTO_UPDATE)) {
            boolean realtime = VellumPreferences.isRealtimeEnabled();
            AutoUpdateService.get().setEnabled(realtime);
            AutoUpdateService.get().start();
            syncRealtimeToggleState(realtime);
        }
        if (enabled.contains(Capability.SYNC_ENGINE)) {
            SyncEngineService.get().start();
        }
        if (enabled.contains(Capability.PRESENCE)) {
            PresenceService.get().start();
        }
        if (enabled.contains(Capability.SPECULATION)) {
            SpeculationService.get().start();
        }
        if (enabled.contains(Capability.JOIN_DIAGNOSTICS)) {
            JoinDiagnosticsAutoReveal.get().start();
        }
    }

    /**
     * Tear down the enabled capabilities: stop the enabled services, then persist the workspace. Call from the host
     * advisor's {@code preShutdown()} before any host-specific teardown ({@code LocalServer.stopIfRunning()}). Services
     * are stopped before the display goes away; the workspace is persisted last so pending edits survive the restart.
     */
    public void stop() {
        if (enabled.contains(Capability.AUTO_UPDATE)) {
            AutoUpdateService.get().shutdown();
        }
        if (enabled.contains(Capability.SYNC_ENGINE)) {
            SyncEngineService.get().stop();
        }
        if (enabled.contains(Capability.PRESENCE)) {
            PresenceService.get().shutdown();
        }
        if (enabled.contains(Capability.SPECULATION)) {
            SpeculationService.get().shutdown();
        }
        if (enabled.contains(Capability.JOIN_DIAGNOSTICS)) {
            JoinDiagnosticsAutoReveal.get().shutdown();
        }
        if (enabled.contains(Capability.WORKSPACE)) {
            WorkspaceView model = WorkbenchSession.workspaceView();
            if (model != null && model.isLoaded()) {
                model.persist();
            }
        }
    }

    /**
     * The Eclipse instance area (the workbench's workspace root). Shared by every host so a shell and the full app
     * resolve the same on-disk workspace.
     *
     * <p>The parse is {@link PlatformLocations}'s, and that is the whole of the change here. This method used to
     * do its own, through {@code URIUtil.toFile(URIUtil.toURI(url))}, and its javadoc claimed that made "encoded
     * spaces" resolve — <b>the single case that technique gets wrong.</b> {@code URIUtil} re-encodes a
     * {@code file:} path with the multi-argument {@code URI} constructor, so an already-encoded
     * {@code .../Jane%20Doe/ws} double-encodes and comes back as a directory named literally {@code Jane%20Doe}.
     * It was right about the raw form Equinox actually emits, which is why nothing had noticed.
     *
     * <p>Meanwhile {@code ChildProcessServerLauncher} had a <em>second</em> implementation that was wrong about
     * the raw form, so the shell and the server launcher disagreed about where the workspace was — the exact
     * thing the first sentence above promises cannot happen. One parse now, in the bundle both can reach.
     */
    public static Path instanceAreaRoot() {
        var location = Platform.getInstanceLocation();
        if (location != null) {
            Path resolved = PlatformLocations.toPath(location.getURL());
            if (resolved != null) {
                return resolved;
            }
        }
        return Paths.get(System.getProperty("user.home"), ".vellum-workbench", "workspace");
    }

    /** Reflect the persisted realtime preference on the toggle command so its checkbox/button matches at launch. */
    private static void syncRealtimeToggleState(boolean realtimeEnabled) {
        ICommandService commands = PlatformUI.getWorkbench().getService(ICommandService.class);
        if (commands == null) {
            return;
        }
        Command command = commands.getCommand("com.vellum.workbench.ui.toggleRealtime");
        State state = command.getState("org.eclipse.ui.commands.toggleState");
        if (state != null) {
            state.setValue(realtimeEnabled);
        }
    }
}
