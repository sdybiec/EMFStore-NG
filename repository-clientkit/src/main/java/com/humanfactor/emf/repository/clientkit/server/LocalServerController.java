package com.humanfactor.emf.repository.clientkit.server;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import java.net.URI;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;

/**
 * Drives the bundled Local Vellum through its lifecycle (drill-down {@code vellum-rcp-local-server-and-acl.md},
 * Part A): {@link #start} launches the server and polls {@link ReadinessProbe} until it is ready or the attempt
 * budget is exhausted; {@link #stop} shuts it down. State transitions are published to
 * {@link ServerLifecycleListener}s.
 *
 * <p>All collaboration goes through seams — {@link LocalServerLauncher}, {@link ReadinessProbe}, {@link Sleeper} —
 * so this class has no dependency on {@code repository-server} and is fully headless-testable. It is not
 * thread-safe; the workbench drives it from a single background job.
 */
public final class LocalServerController {

    private final LocalServerLauncher launcher;
    private final ReadinessProbe probe;
    private final Sleeper sleeper;
    private final List<ServerLifecycleListener> listeners = new CopyOnWriteArrayList<>();

    private ServerState state = ServerState.STOPPED;
    private ServerHandle handle;
    private ServerInfo serverInfo;

    public LocalServerController(LocalServerLauncher launcher, ReadinessProbe probe) {
        this(launcher, probe, Sleeper.threadSleep());
    }

    public LocalServerController(LocalServerLauncher launcher, ReadinessProbe probe, Sleeper sleeper) {
        this.launcher = Objects.requireNonNull(launcher, "launcher");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public ServerState state() {
        return state;
    }

    /** The connection descriptor for the running server; empty unless the state is {@link ServerState#RUNNING}. */
    public Optional<ServerInfo> serverInfo() {
        return Optional.ofNullable(serverInfo);
    }

    /**
     * Launch the server and wait for readiness (drill-down Part A). Returns {@code true} once
     * {@link ServerState#RUNNING}; returns {@code false} and transitions to {@link ServerState#FAILED} if the
     * server never becomes ready within the configured attempts. Throws {@link LocalServerException} (and
     * transitions to FAILED) if the launch itself fails.
     *
     * @throws IllegalStateException if the server is already STARTING or RUNNING
     */
    public boolean start(LocalServerConfig config) {
        Objects.requireNonNull(config, "config");
        if (state.isActive()) {
            throw new IllegalStateException("server already " + state);
        }
        transition(ServerState.STARTING);
        try {
            handle = launcher.launch(config);
        } catch (RuntimeException e) {
            handle = null;
            transition(ServerState.FAILED);
            throw new LocalServerException("failed to launch local server '" + config.serverId() + "'", e);
        }

        for (int attempt = 1; attempt <= config.maxReadinessAttempts(); attempt++) {
            if (probe.isReady(handle.baseUri())) {
                serverInfo = toServerInfo(config.serverId(), handle.baseUri());
                transition(ServerState.RUNNING);
                return true;
            }
            if (attempt < config.maxReadinessAttempts()) {
                sleeper.sleep(config.pollInterval().toMillis());
            }
        }

        safeStop();
        transition(ServerState.FAILED);
        return false;
    }

    /**
     * Adopt an already-running server (orphan reconciliation, §A.10.5): enter {@link ServerState#RUNNING} around a
     * live {@code handle} without launching or probing, the counterpart of {@link #start}. Used when a prior
     * session's server is reclaimed. {@link #stop} then tears it down through {@code handle} exactly as for a
     * server this controller launched.
     *
     * @throws IllegalStateException if the server is already STARTING or RUNNING
     */
    public void adopt(ServerHandle handle, ServerInfo info) {
        Objects.requireNonNull(handle, "handle");
        Objects.requireNonNull(info, "info");
        if (state.isActive()) {
            throw new IllegalStateException("server already " + state);
        }
        this.handle = handle;
        this.serverInfo = info;
        transition(ServerState.RUNNING);
    }

    /** Stop the server if it is running/starting/failed; a no-op when already stopped. */
    public void stop() {
        if (state == ServerState.STOPPED) {
            return;
        }
        transition(ServerState.STOPPING);
        safeStop();
        serverInfo = null;
        transition(ServerState.STOPPED);
    }

    public void addListener(ServerLifecycleListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(ServerLifecycleListener listener) {
        listeners.remove(listener);
    }

    private void safeStop() {
        if (handle != null) {
            try {
                handle.stop();
            } catch (RuntimeException ignored) {
                // best-effort shutdown; we are tearing down regardless
            }
            handle = null;
        }
    }

    private void transition(ServerState next) {
        ServerState previous = state;
        state = next;
        for (ServerLifecycleListener listener : listeners) {
            listener.serverStateChanged(previous, next);
        }
    }

    private static ServerInfo toServerInfo(String serverId, URI baseUri) {
        String host = baseUri.getHost() == null ? "localhost" : baseUri.getHost();
        int port = baseUri.getPort() != -1 ? baseUri.getPort() : 443;
        return new ServerInfo(serverId, host, port, Protocol.HTTPS, null);
    }
}
