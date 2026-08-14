package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ephemeral presence for the running workbench (design note {@code presence-websocket-channel.md}, Phase&nbsp;5) — the
 * "also here: ana, bob" awareness the Model Explorer paints on a project row. It follows the {@link WorkbenchSession
 * session} and {@link WorkspaceModel workspace}: while connected, it opens a {@link WebSocketPresenceTransport
 * presence WebSocket} to every checked-out server project, announces the local user's presence there, and feeds every
 * project's peer snapshot into one {@link PresenceRegistry}. The RCP counterpart of {@link AutoUpdateService}.
 *
 * <p>Presence is a server opt-in (Jetty-only, {@code vellum.presence.enabled}); the client simply tries to connect and
 * <em>feature-probes</em> from the result — a handshake that reaches the server but is READ-denied ({@link
 * AccessDeniedException}) proves presence is available (just not for that project), while any other connect failure
 * marks it unavailable and the workbench shows no presence (the quiet, safe default). SWT-free; the UI subscribes via
 * {@link #addListener} and refreshes, reading {@link #peersIn} for a project's co-present peers (excluding itself).
 */
public final class PresenceService {

    /** A stable per-project marker: v1 presence is project-granularity ("who else is here"), not per-element. */
    private static final ModelElementId HERE = ModelElementId.fromString("workbench");

    private static final PresenceService INSTANCE = new PresenceService();

    public static PresenceService get() {
        return INSTANCE;
    }

    private final Runnable sessionListener = this::resync;
    private final com.humanfactor.emf.repository.clientkit.WorkspaceListener workspaceListener = event -> resync();
    private final List<Runnable> uiListeners = new CopyOnWriteArrayList<>();

    private final Map<String, PresenceChannel> channels = new ConcurrentHashMap<>();
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
    // Opening a channel is a blocking WebSocket handshake — never on the UI thread. One daemon thread serializes them.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vellum-presence-open");
        thread.setDaemon(true);
        return thread;
    });

    private volatile PresenceRegistry registry = new PresenceRegistry();
    private volatile RepositorySession boundSession;
    private volatile Boolean available; // null = unprobed; TRUE = server offers presence; FALSE = it does not
    private boolean started;

    private PresenceService() {
    }

    /** Begin following the session and workspace. Idempotent. Called from {@code postStartup}. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        WorkbenchSession.addSessionListener(sessionListener);
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace != null) {
            workspace.addListener(workspaceListener);
        }
        resync();
    }

    /** Close every channel and detach the listeners. Idempotent. Called from {@code preShutdown}. */
    public synchronized void shutdown() {
        started = false;
        WorkbenchSession.removeSessionListener(sessionListener);
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        opener.shutdownNow();
        closeAll();
    }

    /** Reconcile the open presence channels with the currently checked-out projects under the current connection. */
    private synchronized void resync() {
        RepositorySession session = WorkbenchSession.repositorySession();
        if (session != boundSession) {
            // A new connection (or a disconnect): drop everything and start fresh — a new registry, unprobed.
            closeAll();
            registry = new PresenceRegistry();
            available = null;
            boundSession = session;
        }
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (session == null || workspace == null || !workspace.isLoaded() || Boolean.FALSE.equals(available)) {
            return; // disconnected, no workspace, or the server does not offer presence
        }
        Set<String> wanted = ConcurrentHashMap.newKeySet();
        for (ProjectNode node : workspace.projects()) {
            if (node.state() == ProjectState.LOCAL) {
                continue; // a purely local project is on no server — no one to be present with
            }
            wanted.add(node.projectId());
            if (!channels.containsKey(node.projectId()) && starting.add(node.projectId())) {
                RepositorySession forThisOpen = session;
                opener.execute(() -> finishOpen(node.projectId(), forThisOpen, open(forThisOpen, node.projectId())));
            }
        }
        channels.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) {
                return false;
            }
            close(entry.getValue());
            return true;
        });
    }

    /** Open one project's presence channel off the UI thread. Returns {@code null} if it could not be opened. */
    private PresenceChannel open(RepositorySession session, String projectId) {
        try {
            WebSocketPresenceTransport transport = new WebSocketPresenceTransport(session.client());
            PresenceChannel channel = transport.open(projectId, peers -> {
                registry.replace(projectId, peers);
                fire();
            });
            channel.announce(HERE); // v1: announce project-level presence ("I have this project open and am online")
            available = Boolean.TRUE;
            return channel;
        } catch (AccessDeniedException noRead) {
            available = Boolean.TRUE; // the server answered (403) — presence exists, this project is just not readable
            return null;
        } catch (RuntimeException failed) {
            if (available == null) {
                available = Boolean.FALSE; // first probe failed to reach a presence endpoint — presence is off/absent
            }
            return null; // otherwise a transient failure; the next resync retries this project
        }
    }

    /** Back on the lock after a background {@link #open}: publish the channel unless the world moved on meanwhile. */
    private synchronized void finishOpen(String projectId, RepositorySession session, PresenceChannel channel) {
        starting.remove(projectId);
        if (channel == null) {
            return;
        }
        if (WorkbenchSession.repositorySession() == session && isCheckedOut(projectId)
                && !channels.containsKey(projectId)) {
            channels.put(projectId, channel);
            fire(); // a fresh channel may already carry peers
        } else {
            close(channel); // the world moved on while it was opening — do not leak it
        }
    }

    private static boolean isCheckedOut(String projectId) {
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        return workspace != null && workspace.projects().stream()
                .anyMatch(n -> n.projectId().equals(projectId) && n.state() != ProjectState.LOCAL);
    }

    /** The other users present in a project (excluding the local user). Empty when presence is off or no one else. */
    public List<String> peersIn(String projectId) {
        String me = WorkbenchSession.clientSession() == null
                ? null
                : WorkbenchSession.clientSession().username().orElse(null);
        return registry.presentIn(projectId).stream()
                .map(Presence::username)
                .filter(user -> !user.equals(me))
                .distinct()
                .toList();
    }

    /** Subscribe to presence changes (a UI refresh callback). The handle unsubscribes on close. */
    public AutoCloseable addListener(Runnable onChange) {
        uiListeners.add(onChange);
        return () -> uiListeners.remove(onChange);
    }

    private void fire() {
        for (Runnable listener : uiListeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // a listener must never break presence delivery
            }
        }
    }

    private void closeAll() {
        starting.clear();
        channels.values().forEach(PresenceService::close);
        channels.clear();
    }

    private static void close(PresenceChannel channel) {
        try {
            channel.close();
        } catch (RuntimeException ignored) {
            // best-effort
        }
    }
}
