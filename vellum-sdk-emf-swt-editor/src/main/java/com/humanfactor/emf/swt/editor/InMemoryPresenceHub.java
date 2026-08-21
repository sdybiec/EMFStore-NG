package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.workspace.realtime.Presence;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A tiny in-process presence bus so several {@link InMemoryVellumPresence} clients can see each other with no network —
 * the presence-side analogue of {@link InMemoryVellumServer}. It holds, per project, the latest {@link Presence} each
 * username announced, and pushes an authoritative snapshot of a project's live peers to every registered client whenever
 * that project changes. Each client feeds those snapshots into its own {@code PresenceRegistry.replace(...)}, exactly the
 * way the real {@link com.humanfactor.emf.repository.clientkit.realtime.PresenceManager} feeds a WebSocket
 * {@code present} frame into the registry — so the shell's decoration exercises the real client-side presence model.
 *
 * <p>It is deliberately not the real hub: no TTL expiry (a client that never re-announces lingers), no READ gating, no
 * heartbeat. That is enough for the sample's two-client demo; a deployment swaps the whole seam for a connection-backed
 * {@code PresenceManager}.
 */
public final class InMemoryPresenceHub {

    /** Receives a project's authoritative live-peer snapshot whenever it changes. */
    public interface Sink {
        void snapshot(String projectId, List<Presence> peers);
    }

    private final Map<String, Map<String, Presence>> byProject = new ConcurrentHashMap<>(); // projectId → user → presence
    private final List<Sink> sinks = new CopyOnWriteArrayList<>();

    /** Register a client. It immediately receives the current snapshot of every project, so a late joiner sees who is
     *  already here; the handle unregisters it. */
    public AutoCloseable register(Sink sink) {
        sinks.add(sink);
        byProject.keySet().forEach(projectId -> sink.snapshot(projectId, snapshotOf(projectId)));
        return () -> sinks.remove(sink);
    }

    /** Record (or refresh) that {@code username} is present in {@code projectId} at {@code pointer}, and notify clients. */
    public void announce(String projectId, String username, ModelElementId pointer) {
        byProject.computeIfAbsent(projectId, key -> new ConcurrentHashMap<>())
                .put(username, new Presence(username, pointer, Instant.now()));
        fire(projectId);
    }

    /** Drop {@code username} from {@code projectId} (a clean "left") and notify clients if it changed anything. */
    public void withdraw(String projectId, String username) {
        Map<String, Presence> peers = byProject.get(projectId);
        if (peers != null && peers.remove(username) != null) {
            fire(projectId);
        }
    }

    private void fire(String projectId) {
        List<Presence> snapshot = snapshotOf(projectId);
        for (Sink sink : sinks) {
            try {
                sink.snapshot(projectId, snapshot);
            } catch (RuntimeException ignored) {
                // advisory — a client's repaint must never break presence delivery
            }
        }
    }

    private List<Presence> snapshotOf(String projectId) {
        Map<String, Presence> peers = byProject.get(projectId);
        return peers == null ? List.of() : List.copyOf(peers.values());
    }
}
