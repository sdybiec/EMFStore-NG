package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * The client-side model of who else is editing a project (offline-client spec §10.5): ephemeral, advisory awareness — never
 * persisted, never authoritative. Peers {@linkplain #announce announce} their {@link Presence} (who, at which
 * structure node, since when) and the registry keeps a per-project view of the live ones, expiring any peer that
 * stops re-announcing within a TTL (so a crashed or disconnected client fades out instead of lingering). A UI binds
 * to {@link #addListener} to paint "also here: …".
 *
 * <p>Presence rides an out-of-band push channel — a WebSocket in the eventual binding (the version-event SSE is
 * commit-only and deliberately not a presence channel, per the realtime design note). This registry is that channel's
 * client model: transport-agnostic, thread-safe, and headless-testable; a transport feeds {@link #announce} /
 * {@link #withdraw} as peer messages arrive. Until a WebSocket transport lands it has no live cross-process source —
 * the model and its expiry semantics are complete and pinned by tests, ready to bind.
 */
public final class PresenceRegistry {

    private record Entry(Presence presence, long lastSeenMillis) {}

    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<String, Map<String, Entry>> byProject = new ConcurrentHashMap<>(); // projectId → username → entry
    private final CopyOnWriteArrayList<BiConsumer<String, List<Presence>>> listeners = new CopyOnWriteArrayList<>();

    /** A registry expiring peers after 30&nbsp;s without a re-announce, on the wall clock. */
    public PresenceRegistry() {
        this(Duration.ofSeconds(30), System::currentTimeMillis);
    }

    public PresenceRegistry(Duration ttl, LongSupplier clock) {
        this.ttlMillis = Objects.requireNonNull(ttl, "ttl").toMillis();
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Record or refresh a peer's presence in a project (resets its TTL). Fires listeners with the fresh view. */
    public void announce(String projectId, Presence presence) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(presence, "presence");
        byProject.computeIfAbsent(projectId, k -> new ConcurrentHashMap<>())
                .put(presence.username(), new Entry(presence, clock.getAsLong()));
        fire(projectId);
    }

    /**
     * Replace a project's live view with an authoritative snapshot — a server {@code present} frame delivered over a
     * {@link PresenceTransport}. Snapshot sources are self-authoritative (the server already expired stale peers), so
     * this swaps the whole project view and fires listeners once. Each entry is stamped with the current time, so the
     * TTL still acts as a backstop: if snapshots stop arriving (a dead channel), the stale peers fade out rather than
     * linger forever.
     */
    public void replace(String projectId, List<Presence> peers) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(peers, "peers");
        long now = clock.getAsLong();
        Map<String, Entry> fresh = new ConcurrentHashMap<>();
        for (Presence presence : peers) {
            fresh.put(presence.username(), new Entry(presence, now));
        }
        byProject.put(projectId, fresh);
        fire(projectId);
    }

    /** Drop a peer's presence explicitly (a clean "left"). Fires listeners if it changed anything. */
    public void withdraw(String projectId, String username) {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(username, "username");
        Map<String, Entry> peers = byProject.get(projectId);
        if (peers != null && peers.remove(username) != null) {
            fire(projectId);
        }
    }

    /** The live (non-expired) peers present in a project, sorted by username. Prunes expired entries as it reads. */
    public List<Presence> presentIn(String projectId) {
        Map<String, Entry> peers = byProject.get(Objects.requireNonNull(projectId, "projectId"));
        if (peers == null) {
            return List.of();
        }
        long now = clock.getAsLong();
        peers.entrySet().removeIf(entry -> isExpired(entry.getValue(), now));
        List<Presence> present = new ArrayList<>();
        for (Entry entry : peers.values()) {
            present.add(entry.presence());
        }
        present.sort(Comparator.comparing(Presence::username));
        return List.copyOf(present);
    }

    /**
     * The live peers present <em>at a specific structure element</em> in a project (per-element granularity, offline-client spec §10.5)
     * — those whose latest announce pinned them to {@code element}. Matching is by <b>element</b>: a peer carrying a
     * character-level caret ({@code element#42}) still matches {@code element}, so the "also here" decoration survives
     * the finer granularity. Sorted by username; prunes expired entries as it reads. A peer at another element (or at
     * the project root) is excluded.
     */
    public List<Presence> peersAt(String projectId, com.humanfactor.emf.repository.model.ModelElementId element) {
        com.humanfactor.emf.repository.model.ModelElementId target =
                PresenceLocation.parse(Objects.requireNonNull(element, "element")).element();
        return presentIn(projectId).stream()
                .filter(presence -> target.equals(PresenceLocation.parse(presence.structureNode()).element()))
                .toList();
    }

    /**
     * The peers whose caret is within a structure element (character-level cursors, design note
     * {@code presence-websocket-channel.md}) — every peer at {@code element} that carries a caret, paired with its
     * parsed {@link PresenceLocation}, for an editor that renders remote carets. Sorted by username; prunes expired
     * entries as it reads. A peer present on the element but at no particular character (element-level) is excluded, so
     * the caret layer shows only real carets.
     */
    public List<PresenceCursor> cursorsAt(String projectId,
            com.humanfactor.emf.repository.model.ModelElementId element) {
        com.humanfactor.emf.repository.model.ModelElementId target =
                PresenceLocation.parse(Objects.requireNonNull(element, "element")).element();
        List<PresenceCursor> cursors = new ArrayList<>();
        for (Presence presence : presentIn(projectId)) {
            PresenceLocation location = PresenceLocation.parse(presence.structureNode());
            if (location.hasCaret() && target.equals(location.element())) {
                cursors.add(new PresenceCursor(presence.username(), location));
            }
        }
        return List.copyOf(cursors);
    }

    /** Subscribe to presence changes for any project; the callback gets the projectId and its current live view. */
    public AutoCloseable addListener(BiConsumer<String, List<Presence>> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
        return () -> listeners.remove(listener);
    }

    private boolean isExpired(Entry entry, long now) {
        return now - entry.lastSeenMillis() >= ttlMillis;
    }

    private void fire(String projectId) {
        if (listeners.isEmpty()) {
            return;
        }
        List<Presence> snapshot = presentIn(projectId);
        for (BiConsumer<String, List<Presence>> listener : listeners) {
            try {
                listener.accept(projectId, snapshot);
            } catch (RuntimeException listenerFailed) {
                // advisory only — a listener must never break presence delivery
            }
        }
    }
}
