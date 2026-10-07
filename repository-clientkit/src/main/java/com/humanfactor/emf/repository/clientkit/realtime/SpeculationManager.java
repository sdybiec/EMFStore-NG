package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * The headless orchestration behind speculative previews (offline-client spec §10.6; ADR 0006 phase 5) — the
 * speculation counterpart of {@link PresenceManager}, and the half that makes a display possible rather than a
 * viewer with nothing to view.
 *
 * <h2>It publishes as well as receives, and that is a consent decision</h2>
 * Presence announces a <em>pointer</em>. This announces <b>the local user's uncommitted operations</b> — their
 * work-in-progress, to everyone holding READ on the project, before they have decided it is worth committing. So
 * {@link World#enabled()} is a <b>participation</b> flag, not a reception one: a host that turns this on both shows
 * its user other people's in-progress edits and shows their in-progress edits to other people. A receive-only mode
 * was deliberately not built — it would let a client watch everyone's drafts while publishing none of its own, which
 * is not a setting anyone should be able to choose quietly.
 *
 * <p>Nothing is published for a project whose {@link ProjectSpace} is not already open. Opening one is a real action
 * with real cost, and a preview feature must not cause it.
 *
 * <h2>Publishing an increment stream from a list that can be rewritten</h2>
 * {@link SpeculationChannel} carries increments, so this class has to turn "the pending list changed" into "here are
 * the next operations" — and the pending list is not append-only. A commit empties it, a revert empties it, an undo
 * shortens it, and {@code canonizePending} can rewrite it in place at the same length. So the rule is a <b>prefix
 * check</b>, not a length check: if what is pending still begins with everything already published, the tail is
 * sent; otherwise the stream is {@linkplain SpeculationChannel#abandon abandoned} and a fresh one starts carrying
 * whatever is pending now.
 *
 * <p>A length check alone would miss the canonize case entirely and publish nothing, leaving every peer previewing
 * operations that no longer exist — and the gap rule could not catch it, because the numbering would stay perfectly
 * contiguous.
 *
 * <p>Like presence, speculation is a server opt-in and the client <em>feature-probes</em> from the connect result: a
 * handshake that reaches the server but is READ-denied ({@link AccessDeniedException}) proves the channel exists,
 * while any other connect failure marks it unavailable and the host shows nothing.
 */
public final class SpeculationManager implements AutoCloseable {

    /** The current speculation world the host exposes; never {@code null}. */
    public interface WorldSource {
        World current();
    }

    /**
     * One project this manager may speculate on: its id, and its {@link ProjectSpace} if the host already has it
     * open ({@code null} otherwise).
     *
     * <p>Deliberately <b>not</b> a {@code ProjectSpaceView}, which is what {@link PresenceManager} takes. Presence
     * needs only a project id and a lifecycle state from the view, so taking the view costs it nothing. This manager
     * needs the open space and its pending operations — and a {@code ProjectSpaceView} cannot be constructed outside
     * its own package, which is precisely why {@code PresenceManager} has no test. Narrowing the requirement to what
     * is actually used is what makes this class testable headless, and the host's mapping is two lines.
     *
     * <p>A purely local project (on no server) is simply not in the list: there is nobody to preview with.
     */
    public record Editable(String projectId, ProjectSpace openSpace) {
        public Editable {
            Objects.requireNonNull(projectId, "projectId");
        }
    }

    /**
     * A snapshot of the speculation world: the connection ({@code null} when disconnected), whether the workspace is
     * loaded and its server projects, whether the user is participating, and the local username.
     */
    public record World(RepositoryHttpClient client, boolean workspaceLoaded, List<Editable> serverProjects,
                        boolean enabled, String username) {
    }

    private final WorldSource world;
    private final Function<RepositoryHttpClient, SpeculationTransport> transports;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    private final Map<String, SpeculationChannel> channels = new ConcurrentHashMap<>();
    // What has been handed to each project's channel, kept verbatim so the prefix check above can be made.
    private final Map<String, List<AbstractOperation>> published = new ConcurrentHashMap<>();
    // The change listener registered on each open ProjectSpace, so typing publishes without waiting for a resync.
    private final Map<String, Runnable> spaceListeners = new ConcurrentHashMap<>();
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
    // Opening a channel is a blocking WebSocket handshake — never on a UI or writer thread.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vellum-speculation-open");
        thread.setDaemon(true);
        return thread;
    });

    private volatile SpeculationRegistry registry = new SpeculationRegistry();
    private volatile RepositoryHttpClient boundClient;
    private volatile Boolean available; // null = unprobed; TRUE = the server offers speculation; FALSE = it does not
    private volatile String username;

    /** The production manager: a WebSocket per project over the world's connection. */
    public SpeculationManager(WorldSource world) {
        this(world, WebSocketSpeculationTransport::new);
    }

    /**
     * As above, with the transport injected — the in-memory binding lets this whole class, publishing loop included,
     * be driven headless with no server. {@code PresenceManager} has no such seam and no test; that is the lesson
     * being applied rather than copied.
     */
    public SpeculationManager(WorldSource world, Function<RepositoryHttpClient, SpeculationTransport> transports) {
        this.world = Objects.requireNonNull(world, "world");
        this.transports = Objects.requireNonNull(transports, "transports");
    }

    /** Reconcile the open channels with the checked-out projects, and publish any new local pending operations. */
    public synchronized void resync() {
        World now = world.current();
        RepositoryHttpClient client = now.client();
        if (client != boundClient) {
            // A new connection (or a disconnect): drop everything. Previews from the old connection are from before
            // a gap we cannot see across, which is the reconnect rule applied to the coarser event.
            closeAll();
            registry = new SpeculationRegistry();
            available = null;
            boundClient = client;
        }
        username = now.username();
        if (!now.enabled()) {
            // Participation turned off: stop publishing and stop showing. Both halves, because the flag is one.
            if (!channels.isEmpty()) {
                closeAll();
                registry = new SpeculationRegistry();
                fire();
            }
            return;
        }
        if (client == null || !now.workspaceLoaded() || Boolean.FALSE.equals(available)) {
            return; // disconnected, no workspace, or the server does not offer speculation
        }
        Set<String> wanted = ConcurrentHashMap.newKeySet();
        for (Editable node : now.serverProjects()) {
            wanted.add(node.projectId());
            if (!channels.containsKey(node.projectId()) && starting.add(node.projectId())) {
                RepositoryHttpClient forThisOpen = client;
                opener.execute(() -> finishOpen(node.projectId(), forThisOpen,
                        open(forThisOpen, node.projectId())));
            }
        }
        channels.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) {
                return false;
            }
            detach(entry.getKey(), now);
            close(entry.getValue());
            published.remove(entry.getKey());
            return true;
        });
        for (String projectId : channels.keySet()) {
            publish(projectId, now);
        }
    }

    /** Open one project's channel off the caller's thread. Returns {@code null} if it could not be opened. */
    private SpeculationChannel open(RepositoryHttpClient client, String projectId) {
        try {
            // The sink is captured from the registry as it is NOW, rather than read from the field on each frame.
            // On a disconnect, resync() closes the channels and then installs a fresh registry; a frame already in
            // flight on a closing channel's reader thread would, with a field read, land in the new registry — a
            // preview from before the gap surviving the reset that exists to remove it. Captured, it lands in the
            // registry being discarded, which is where it belongs.
            SpeculationRegistry target = registry;
            SpeculationTransport.Sink into = target.sinkFor(projectId);
            SpeculationChannel channel = transports.apply(client).open(projectId, new SpeculationTransport.Sink() {
                @Override
                public void speculated(String origin, long seq, List<AbstractOperation> ops) {
                    into.speculated(origin, seq, ops);
                    fire(); // a peer typed; the host must repaint, or the display never updates
                }

                @Override
                public void abandoned(String origin) {
                    into.abandoned(origin);
                    fire();
                }

                @Override
                public void reset() {
                    into.reset();
                    fire();
                }
            });
            available = Boolean.TRUE;
            return channel;
        } catch (AccessDeniedException noRead) {
            available = Boolean.TRUE; // the server answered (403) — the channel exists, this project is not readable
            return null;
        } catch (RuntimeException failed) {
            if (available == null) {
                available = Boolean.FALSE; // the first probe never reached a speculation endpoint
            }
            return null; // otherwise transient; the next resync retries this project
        }
    }

    /** Back on the lock after a background {@link #open}: publish the channel unless the world moved on meanwhile. */
    private synchronized void finishOpen(String projectId, RepositoryHttpClient client, SpeculationChannel channel) {
        starting.remove(projectId);
        if (channel == null) {
            return;
        }
        World now = world.current();
        if (now.client() == client && now.enabled() && isCheckedOut(now, projectId)
                && !channels.containsKey(projectId)) {
            channels.put(projectId, channel);
            attach(projectId, now);
            publish(projectId, now); // an edit already in progress when the channel opened is published at once
            fire();                  // and the fresh channel may already carry a peer's stream
        } else {
            close(channel); // the world moved on while it was opening — do not leak it
        }
    }

    /**
     * Send whatever of {@code projectId}'s pending operations the peers have not seen.
     *
     * <p>The prefix check is the whole of it, and the {@code else} branch is the interesting half: a pending list that
     * no longer begins with what was published is a commit, a revert, an undo or a canonize, and in every one of those
     * cases the peers are previewing operations that no longer exist. Abandoning says so; the fresh stream then
     * carries whatever is still pending, numbered from 1.
     */
    private void publish(String projectId, World now) {
        SpeculationChannel channel = channels.get(projectId);
        ProjectSpace space = openSpaceOf(now, projectId);
        if (channel == null || space == null) {
            return; // no channel, or the project is not open — a preview must not open one
        }
        List<AbstractOperation> pending = List.copyOf(space.pendingOperations());
        List<AbstractOperation> sent = published.getOrDefault(projectId, List.of());
        if (pending.size() >= sent.size() && pending.subList(0, sent.size()).equals(sent)) {
            if (pending.size() > sent.size()) {
                speculate(channel, pending.subList(sent.size(), pending.size()));
                published.put(projectId, pending);
            }
            return;
        }
        abandon(channel);
        published.put(projectId, List.of());
        if (!pending.isEmpty()) {
            speculate(channel, pending);
            published.put(projectId, pending);
        }
    }

    /** Register the per-edit trigger, so a keystroke publishes without waiting for the host's next resync. */
    private void attach(String projectId, World now) {
        ProjectSpace space = openSpaceOf(now, projectId);
        if (space == null || spaceListeners.containsKey(projectId)) {
            return;
        }
        Runnable listener = () -> onLocalEdit(projectId);
        spaceListeners.put(projectId, listener);
        space.addChangeListener(listener);
    }

    private void detach(String projectId, World now) {
        Runnable listener = spaceListeners.remove(projectId);
        ProjectSpace space = openSpaceOf(now, projectId);
        if (listener != null && space != null) {
            space.removeChangeListener(listener);
        }
    }

    /** A local operation was recorded: publish the tail. Separate method so the lock is taken off the edit path. */
    private synchronized void onLocalEdit(String projectId) {
        World now = world.current();
        if (now.enabled()) {
            publish(projectId, now);
        }
    }

    /** The already-open {@link ProjectSpace} of a checked-out project, or {@code null} — never opens one. */
    private static ProjectSpace openSpaceOf(World world, String projectId) {
        for (Editable node : world.serverProjects()) {
            if (node.projectId().equals(projectId)) {
                return node.openSpace();
            }
        }
        return null;
    }

    private static boolean isCheckedOut(World world, String projectId) {
        return world.serverProjects().stream().anyMatch(n -> n.projectId().equals(projectId));
    }

    /** The peers with a live preview in a project (excluding the local user), sorted. */
    public List<String> speculatingIn(String projectId) {
        String me = username;
        List<String> peers = new ArrayList<>(registry.previewsIn(projectId).keySet());
        peers.removeIf(peer -> peer.equals(me));
        return List.copyOf(peers);
    }

    /**
     * What can be shown about {@code origin}'s in-flight edit here — the §10.6 rebase against the local project.
     *
     * <p>{@link SpeculativeView#none} when that peer has no live stream, and also when the project's
     * {@link ProjectSpace} is not open: there is then nothing to rebase against and nothing on screen to decorate.
     * {@link #speculatingIn} still reports the peer in that case, so a project-level "ana is editing" survives a
     * closed project while the per-element detail does not.
     */
    public SpeculativeView viewOf(String projectId, String origin) {
        List<AbstractOperation> speculation = registry.preview(projectId, origin);
        if (speculation.isEmpty()) {
            return SpeculativeView.none(origin);
        }
        ProjectSpace space = openSpaceOf(world.current(), projectId);
        if (space == null) {
            return SpeculativeView.none(origin);
        }
        return SpeculativeView.of(origin, space.project(), space.pendingOperations(), speculation);
    }

    /** Every peer's view in a project, in {@link #speculatingIn} order. */
    public List<SpeculativeView> viewsIn(String projectId) {
        List<SpeculativeView> views = new ArrayList<>();
        for (String origin : speculatingIn(projectId)) {
            views.add(viewOf(projectId, origin));
        }
        return List.copyOf(views);
    }

    /** The peers whose in-flight edit touches {@code element} — the per-row decoration query. */
    public List<SpeculativeView> viewsAt(String projectId, ModelElementId element) {
        Objects.requireNonNull(element, "element");
        List<SpeculativeView> at = new ArrayList<>();
        for (SpeculativeView view : viewsIn(projectId)) {
            if (view.touches(element)) {
                at.add(view);
            }
        }
        return List.copyOf(at);
    }

    /** Subscribe to preview changes (a refresh callback). The handle unsubscribes on close. */
    public AutoCloseable addListener(Runnable onChange) {
        listeners.add(onChange);
        return () -> listeners.remove(onChange);
    }

    private void fire() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // a listener must never break frame delivery
            }
        }
    }

    private static void speculate(SpeculationChannel channel, List<AbstractOperation> ops) {
        try {
            channel.speculate(ops);
        } catch (RuntimeException ignored) {
            // advisory — a failed send is dropped, and the peers' gap rule drops the preview rather than show part
        }
    }

    private static void abandon(SpeculationChannel channel) {
        try {
            channel.abandon();
        } catch (RuntimeException ignored) {
            // best-effort
        }
    }

    private void closeAll() {
        starting.clear();
        World now = world.current();
        for (String projectId : List.copyOf(spaceListeners.keySet())) {
            detach(projectId, now);
        }
        channels.values().forEach(SpeculationManager::close);
        channels.clear();
        published.clear();
    }

    private static void close(SpeculationChannel channel) {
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

    /** The registry the open channels feed — for a host that wants the raw previews. */
    public SpeculationRegistry previews() {
        return registry;
    }
}
