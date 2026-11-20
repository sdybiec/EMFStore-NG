package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The headless orchestration behind ephemeral presence (ADR&nbsp;0011; presence-websocket-channel design note) — the
 * "also here: ana, bob" awareness a host paints on a project. While connected it opens a
 * {@link WebSocketPresenceTransport presence WebSocket} to every checked-out server project, announces the local
 * user's location there, and feeds every project's peer snapshot into one {@link PresenceRegistry}. It is toolkit-free:
 * the host supplies the current connection, project set, heartbeat, enabled flag, and username through a
 * {@link WorldSource}, and subscribes for change notifications through {@link #addListener}.
 *
 * <p>Presence is a server opt-in; the client tries to connect and <em>feature-probes</em> from the result — a
 * handshake that reaches the server but is READ-denied ({@link AccessDeniedException}) proves presence is available
 * (just not for that project), while any other connect failure marks it unavailable and the host shows no presence
 * (the quiet, safe default). Channels open off a single daemon thread (the handshake is blocking) and are reconciled
 * with the world on every {@link #resync()}.
 */
public final class PresenceManager implements AutoCloseable {

    /** The current presence world the host exposes; never {@code null} (a disconnected world has a {@code null} client). */
    public interface WorldSource {
        World current();
    }

    /**
     * A snapshot of the presence world: the connection ({@code null} when disconnected), whether the workspace is
     * loaded and its checked-out projects, the heartbeat interval, whether presence is enabled in the host, and the
     * local username. The {@code client} doubles as the connection identity used to reset on connect/disconnect.
     */
    public record World(RepositoryHttpClient client, boolean workspaceLoaded, List<ProjectSpaceView> serverProjects,
                        Duration heartbeat, boolean enabled, String username) {
    }

    /**
     * The project-root marker: the user is "present here" in a project without being on a specific element. Selecting a
     * structure node refines it to that element's {@link ModelElementId} (per-element granularity).
     */
    public static final ModelElementId PROJECT_ROOT = ModelElementId.fromString("workbench:root");

    private final WorldSource world;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private final Map<String, PresenceChannel> channels = new ConcurrentHashMap<>();
    // The structure node the local user is at in each project (absent ⇒ the project root). Selecting an element updates
    // it; the open channel re-announces so peers see where this user moved.
    private final Map<String, ModelElementId> located = new ConcurrentHashMap<>();
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
    // Opening a channel is a blocking WebSocket handshake — never on the writer loop. One daemon thread serializes them.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vellum-presence-open");
        thread.setDaemon(true);
        return thread;
    });

    private volatile PresenceRegistry registry = new PresenceRegistry();
    private volatile RepositoryHttpClient boundClient;
    private volatile Boolean available; // null = unprobed; TRUE = server offers presence; FALSE = it does not
    private volatile String username;

    public PresenceManager(WorldSource world) {
        this.world = Objects.requireNonNull(world, "world");
    }

    /** Reconcile the open presence channels with the currently checked-out projects under the current connection. */
    public synchronized void resync() {
        World now = world.current();
        RepositoryHttpClient client = now.client();
        if (client != boundClient) {
            // A new connection (or a disconnect): drop everything and start fresh — a new registry, unprobed.
            closeAll();
            registry = new PresenceRegistry();
            available = null;
            boundClient = client;
        }
        username = now.username();
        if (!now.enabled()) {
            // Presence turned off in the host: tear down any open channels and stop announcing.
            if (!channels.isEmpty()) {
                closeAll();
                registry = new PresenceRegistry();
                fire();
            }
            return;
        }
        if (client == null || !now.workspaceLoaded() || Boolean.FALSE.equals(available)) {
            return; // disconnected, no workspace, or the server does not offer presence
        }
        Set<String> wanted = ConcurrentHashMap.newKeySet();
        for (ProjectSpaceView node : now.serverProjects()) {
            if (node.state() == ProjectState.LOCAL) {
                continue; // a purely local project is on no server — no one to be present with
            }
            wanted.add(node.projectId());
            if (!channels.containsKey(node.projectId()) && starting.add(node.projectId())) {
                RepositoryHttpClient forThisOpen = client;
                Duration heartbeat = now.heartbeat();
                opener.execute(() -> finishOpen(node.projectId(), forThisOpen,
                        open(forThisOpen, node.projectId(), heartbeat)));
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

    /** Open one project's presence channel off the writer loop. Returns {@code null} if it could not be opened. */
    private PresenceChannel open(RepositoryHttpClient client, String projectId, Duration heartbeat) {
        try {
            WebSocketPresenceTransport transport = new WebSocketPresenceTransport(client, heartbeat);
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
    private synchronized void finishOpen(String projectId, RepositoryHttpClient client, PresenceChannel channel) {
        starting.remove(projectId);
        if (channel == null) {
            return;
        }
        World now = world.current();
        if (now.client() == client && isCheckedOut(now, projectId) && !channels.containsKey(projectId)) {
            channels.put(projectId, channel);
            // Announce the user's presence at the current location for this project (its selected element, or the
            // project root) so a connected-but-not-yet-announced connection becomes visible in the peer view.
            announceTo(channel, located.getOrDefault(projectId, PROJECT_ROOT));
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

    private static boolean isCheckedOut(World world, String projectId) {
        return world.serverProjects().stream()
                .anyMatch(n -> n.projectId().equals(projectId) && n.state() != ProjectState.LOCAL);
    }

    /** The other users present in a project (excluding the local user). Empty when presence is off or no one else. */
    public List<String> peersIn(String projectId) {
        return others(registry.presentIn(projectId));
    }

    /** The other users present at a specific structure node in a project (per-element granularity). */
    /**
     * Who else is in {@code projectId} and where each of them is: one {@link Presence} per other user, the local
     * user left out. {@link PresenceRollup} turns these locations into the structure nodes each lies within.
     */
    public List<Presence> othersIn(String projectId) {
        String me = me();
        Map<String, Presence> byUser = new java.util.LinkedHashMap<>();
        for (Presence presence : registry.presentIn(projectId)) {
            if (!presence.username().equals(me)) {
                byUser.putIfAbsent(presence.username(), presence);
            }
        }
        return List.copyOf(byUser.values());
    }

    /**
     * Whether the server has answered that it offers no presence, which is how "presence is off" differs from
     * "nobody else is here". False until a probe has failed, and again after a reconnect, which starts a new probe.
     */
    public boolean isUnavailable() {
        return Boolean.FALSE.equals(available);
    }

    public List<String> peersAt(String projectId, ModelElementId structureNode) {
        return others(registry.peersAt(projectId, structureNode));
    }

    /** The other users whose caret is within a structure element (character-level cursors), each with a location. */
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
        return username;
    }

    /**
     * Record where the local user is now working — a structure node, or {@code null} for "in this project but at no
     * particular element" (the project root). The user is at a specific element in at most one project at a time, so
     * every other open project reverts to its root marker. Idempotent per (project, pointer).
     */
    public synchronized void announceHere(String projectId, ModelElementId structureNode) {
        announceAt(projectId, structureNode == null ? PROJECT_ROOT : structureNode);
    }

    /**
     * As {@link #announceHere(String, ModelElementId)} but to character precision — a caret or selection within an
     * element. A text-capable editor calls this as the caret moves; {@code null} resolves to the project root.
     */
    public synchronized void announceLocation(String projectId, PresenceLocation location) {
        announceAt(projectId, location == null ? PROJECT_ROOT : location.toPointer());
    }

    /** Announce {@code pointer} in {@code projectId} and revert every other open project to its root marker. */
    private void announceAt(String projectId, ModelElementId pointer) {
        setLocation(projectId, pointer);
        for (String other : channels.keySet()) {
            if (!other.equals(projectId)) {
                setLocation(other, PROJECT_ROOT); // present, but not on a named element in a project you are not navigating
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

    /** Subscribe to presence changes (a refresh callback). The handle unsubscribes on close. */
    public AutoCloseable addListener(Runnable onChange) {
        listeners.add(onChange);
        return () -> listeners.remove(onChange);
    }

    private void fire() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // a listener must never break presence delivery
            }
        }
    }

    private void closeAll() {
        starting.clear();
        channels.values().forEach(PresenceManager::close);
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

    /** Close every channel and release the background opener. */
    @Override
    public synchronized void close() {
        opener.shutdownNow();
        closeAll();
    }
}
