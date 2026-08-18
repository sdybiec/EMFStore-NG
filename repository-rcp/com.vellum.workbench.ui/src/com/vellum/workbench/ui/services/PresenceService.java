package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceChannel;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceCursor;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceLocation;
import com.humanfactor.emf.repository.clientkit.realtime.PresenceRegistry;
import com.humanfactor.emf.repository.clientkit.realtime.WebSocketPresenceTransport;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.time.Duration;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /**
     * The project-root marker: the user is "present here" in a project without being on a specific element (the Phase&nbsp;5
     * baseline — "who else is in this project"). Selecting a structure node in the Model Explorer refines it to that
     * element's {@link ModelElementId} (per-element granularity), which is what a peer's row then matches against.
     */
    private static final ModelElementId ROOT = ModelElementId.fromString("workbench:root");

    private static volatile PresenceService instance;

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} on first use. */
    public static PresenceService get() {
        PresenceService local = instance;
        if (local == null) {
            synchronized (PresenceService.class) {
                local = instance;
                if (local == null) {
                    local = new PresenceService(WorkbenchSession.current());
                    instance = local;
                }
            }
        }
        return local;
    }

    private final WorkbenchContext context;
    private final Runnable sessionListener = this::resync;
    private final com.humanfactor.emf.repository.clientkit.WorkspaceListener workspaceListener = event -> resync();
    private final List<Runnable> uiListeners = new CopyOnWriteArrayList<>();

    private final Map<String, PresenceChannel> channels = new ConcurrentHashMap<>();
    // The structure node the local user is at in each project (absent ⇒ the project root). Selecting an element in the
    // Model Explorer updates it; the open channel re-announces so peers see where this user moved.
    private final Map<String, ModelElementId> located = new ConcurrentHashMap<>();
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

    /** Injects the session context this service follows (the workbench installs one; a test passes its own). */
    public PresenceService(WorkbenchContext context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    /** Begin following the session and workspace. Idempotent. Called from {@code postStartup}. */
    public synchronized void start() {
        if (started) {
            return;
        }
        started = true;
        context.addSessionListener(sessionListener);
        WorkspaceModel workspace = context.workspaceModel();
        if (workspace != null) {
            workspace.addListener(workspaceListener);
        }
        resync();
    }

    /** Close every channel and detach the listeners. Idempotent. Called from {@code preShutdown}. */
    public synchronized void shutdown() {
        started = false;
        context.removeSessionListener(sessionListener);
        WorkspaceModel workspace = context.workspaceModel();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        opener.shutdownNow();
        closeAll();
    }

    /** Reconcile the open presence channels with the currently checked-out projects under the current connection. */
    private synchronized void resync() {
        RepositorySession session = context.repositorySession();
        if (session != boundSession) {
            // A new connection (or a disconnect): drop everything and start fresh — a new registry, unprobed.
            closeAll();
            registry = new PresenceRegistry();
            available = null;
            boundSession = session;
        }
        if (!VellumPreferences.isPresenceEnabled()) {
            // Presence turned off in preferences: tear down any open channels and stop announcing.
            if (!channels.isEmpty()) {
                closeAll();
                registry = new PresenceRegistry();
                fire();
            }
            return;
        }
        WorkspaceModel workspace = context.workspaceModel();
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
            located.remove(entry.getKey()); // a project no longer checked out carries no location
            return true;
        });
    }

    /** Open one project's presence channel off the UI thread. Returns {@code null} if it could not be opened. */
    private PresenceChannel open(RepositorySession session, String projectId) {
        try {
            WebSocketPresenceTransport transport = new WebSocketPresenceTransport(
                    session.client(), Duration.ofSeconds(VellumPreferences.getPresenceHeartbeatSeconds()));
            PresenceChannel channel = transport.open(projectId, peers -> {
                registry.replace(projectId, peers);
                fire();
            });
            // The announce that makes this user visible is deferred to finishOpen, under the lock, so it uses the
            // latest selected location even if the user navigated while this blocking handshake was in flight.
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
        if (context.repositorySession() == session && isCheckedOut(projectId)
                && !channels.containsKey(projectId)) {
            channels.put(projectId, channel);
            // Announce the user's presence at the current location for this project (its selected element, or the
            // project root) so a connected-but-not-yet-announced connection becomes visible in the peer view.
            announceTo(channel, located.getOrDefault(projectId, ROOT));
            fire(); // a fresh channel may already carry peers
        } else {
            close(channel); // the world moved on while it was opening — do not leak it
        }
    }

    private static void announceTo(PresenceChannel channel, ModelElementId node) {
        try {
            channel.announce(node);
        } catch (RuntimeException ignored) {
            // advisory — a failed announce is caught up by the channel's reconnect re-announce or the next selection
        }
    }

    private boolean isCheckedOut(String projectId) {
        WorkspaceModel workspace = context.workspaceModel();
        return workspace != null && workspace.projects().stream()
                .anyMatch(n -> n.projectId().equals(projectId) && n.state() != ProjectState.LOCAL);
    }

    /** The other users present in a project (excluding the local user). Empty when presence is off or no one else. */
    public List<String> peersIn(String projectId) {
        return others(registry.presentIn(projectId));
    }

    /**
     * The other users present <em>at a specific structure node</em> in a project (per-element granularity) — those the
     * Model Explorer paints "also here" on that element's row. Empty when no one else is on that node.
     */
    public List<String> peersAt(String projectId, ModelElementId structureNode) {
        return others(registry.peersAt(projectId, structureNode));
    }

    /**
     * The other users whose caret is within a structure element (character-level cursors) — for an editor that paints
     * remote carets. Each carries a parsed {@link PresenceLocation} with a caret. Empty when no peer has a caret there.
     */
    public List<PresenceCursor> cursorsAt(String projectId, ModelElementId element) {
        String me = me();
        return registry.cursorsAt(projectId, element).stream()
                .filter(cursor -> !cursor.username().equals(me))
                .toList();
    }

    /** Usernames from a peer list, minus the local user, distinct and in list order. */
    private List<String> others(List<Presence> peers) {
        String me = me();
        return peers.stream()
                .map(Presence::username)
                .filter(user -> !user.equals(me))
                .distinct()
                .toList();
    }

    private String me() {
        return context.clientSession() == null
                ? null
                : context.clientSession().username().orElse(null);
    }

    /**
     * Record where the local user is now working — a structure node they selected in the Model Explorer, or {@code null}
     * for "in this project but at no particular element" (the project root). The user is at a specific element in at most
     * one project at a time, so every other open project reverts to its root marker. Idempotent per (project, pointer):
     * an unchanged location does not re-announce. Safe to call from the UI thread.
     */
    public synchronized void announceHere(String projectId, ModelElementId structureNode) {
        announceAt(projectId, structureNode == null ? ROOT : structureNode);
    }

    /**
     * As {@link #announceHere(String, ModelElementId)} but to character precision — a caret or selection within an
     * element (character-level cursors). A text-capable editor calls this as the caret moves; {@code null} resolves to
     * the project root. The caret rides the same opaque pointer, so the server and channel are unchanged. A distinct
     * name (not an overload) keeps {@code announceHere(projectId, null)} unambiguous for the element-level callers.
     */
    public synchronized void announceLocation(String projectId, PresenceLocation location) {
        announceAt(projectId, location == null ? ROOT : location.toPointer());
    }

    /** Announce {@code pointer} in {@code projectId} and revert every other open project to its root marker. */
    private void announceAt(String projectId, ModelElementId pointer) {
        setLocation(projectId, pointer);
        for (String other : channels.keySet()) {
            if (!other.equals(projectId)) {
                setLocation(other, ROOT); // present, but not on a named element in a project you are not navigating
            }
        }
    }

    /** Update a project's announced location and, if its channel is open and the node changed, re-announce it. */
    private void setLocation(String projectId, ModelElementId node) {
        if (node.equals(located.put(projectId, node))) {
            return; // unchanged — no redundant frame
        }
        PresenceChannel channel = channels.get(projectId);
        if (channel != null) {
            announceTo(channel, node);
        }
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
        located.clear();
    }

    private static void close(PresenceChannel channel) {
        try {
            channel.close();
        } catch (RuntimeException ignored) {
            // best-effort
        }
    }
}
