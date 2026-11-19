package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.vellum.ui.host.UiExecutor;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;

/**
 * The headless orchestration behind realtime auto-update (ADR&nbsp;0006; ADR&nbsp;0011). While connected it keeps one
 * {@link AutoUpdater} per checked-out project — each subscribed to the server's version-event stream via
 * {@link SseCommitNotifier} — so a commit made by another client is pulled automatically. It is toolkit-free: the host
 * supplies the current connection and project set through a {@link WorldSource}, marshals the model-mutating update
 * onto its writer loop through a {@link UiExecutor}, applies conflict policy through a {@link ConflictResolution},
 * flags conflict state through a {@link ConflictStatus}, and shows the outcome through {@link AutoUpdateReactions}.
 *
 * <p>The update itself runs through the executor (an {@link UpdateGuard} serializes it with editing); a soft outcome
 * refreshes the host, and a hard {@code CONFLICT} is either resolved by an automatic policy or handed to the host's
 * interactive merge UI. Watchers are (re)started off a single daemon thread — {@code open()} may materialize a large
 * model — and reconciled with the world on every {@link #resync()}.
 */
public final class AutoUpdateManager implements AutoCloseable {

    /** The current auto-update world the host exposes, or {@code null} when disconnected / turned off. */
    public interface WorldSource {
        World current();
    }

    /**
     * A snapshot of what to watch: the connection to subscribe over, the checked-out projects, and the admission
     * policy to apply. The {@code client} doubles as the connection identity used to discard a watch whose connection
     * changed while it was opening.
     */
    public record World(RepositoryHttpClient client, List<ProjectSpaceView> serverProjects, UpdateAdmission admission) {
    }

    /** One live watcher per project: the updater plus the gateway/space a conflict hands to the merge UI. */
    private record Watch(AutoUpdater updater, SyncGateway sync, ProjectSpace space) {
    }

    private final WorldSource world;
    private final UiExecutor ui;
    private final AutoUpdateReactions reactions;
    private final ConflictResolution conflicts;
    private final ConflictStatus status;
    private final Predicate<String> syncing;

    private final Map<String, Watch> watches = new ConcurrentHashMap<>();
    // Project ids whose watch is being set up on the background opener — so resync does not schedule a second start
    // for the same project while its (potentially slow) open() is in flight.
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
    // Opening a project materializes its whole model snapshot; resync may run on the writer loop, so the open must not
    // happen there. A single daemon thread serializes the opens (they are I/O-bound) and never keeps the host alive.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vellum-autoupdate-open");
        thread.setDaemon(true);
        return thread;
    });

    // Retries fetch, and are asked for from the writer loop, so they run here. One thread, so two retries of one
    // project cannot race each other's apply; a daemon, so it never keeps the host alive.
    private final ExecutorService retrier = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "vellum-autoupdate-retry");
        thread.setDaemon(true);
        return thread;
    });

    public AutoUpdateManager(WorldSource world, UiExecutor ui, AutoUpdateReactions reactions,
                             ConflictResolution conflicts, ConflictStatus status) {
        this(world, ui, reactions, conflicts, status, projectId -> false);
    }

    /**
     * As above, with {@code syncing}: whether the host's own commit, update or sync of a project is talking to the
     * server now. Its updates are held while it is, and the host calls {@link #retryDeferred} when it ends. See
     * {@link AutoUpdater#whileSyncing}.
     */
    public AutoUpdateManager(WorldSource world, UiExecutor ui, AutoUpdateReactions reactions,
                             ConflictResolution conflicts, ConflictStatus status, Predicate<String> syncing) {
        this.syncing = Objects.requireNonNull(syncing, "syncing");
        this.world = Objects.requireNonNull(world, "world");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.reactions = Objects.requireNonNull(reactions, "reactions");
        this.conflicts = Objects.requireNonNull(conflicts, "conflicts");
        this.status = Objects.requireNonNull(status, "status");
    }

    /** Reconcile the live watchers with the world the host currently exposes; {@code null} world → watch nothing. */
    public synchronized void resync() {
        World now = world.current();
        if (now == null) {
            stopAll(); // disconnected, no workspace, or turned off: nothing to watch
            return;
        }
        Set<String> wanted = new HashSet<>();
        for (ProjectSpaceView node : now.serverProjects()) {
            if (node.state() == ProjectState.LOCAL) {
                continue; // a purely local project has no server to watch
            }
            wanted.add(node.projectId());
            // Set up the watch off the writer loop — its open() may materialize a large model. Gate on `starting` so a
            // repeated resync does not schedule the same project twice while its open is in flight.
            if (!watches.containsKey(node.projectId()) && starting.add(node.projectId())) {
                RepositoryHttpClient client = now.client();
                UpdateAdmission admission = now.admission();
                opener.execute(() -> finishWatch(node.projectId(), client, startWatch(client, node, admission)));
            }
        }
        watches.entrySet().removeIf(entry -> {
            if (wanted.contains(entry.getKey())) {
                return false;
            }
            entry.getValue().updater().close();
            return true;
        });
    }

    /** Opens the project and subscribes — off the writer loop. Returns {@code null} if either step fails. */
    private Watch startWatch(RepositoryHttpClient client, ProjectSpaceView node, UpdateAdmission admission) {
        try {
            ProjectSpace space = node.open(); // the costly step; safe off the writer loop (ProjectSpaceView.open is synchronized)
            SyncGateway sync = new ControllerSyncGateway(client, space);
            AutoUpdater updater = new AutoUpdater(node.projectId(), Branch.DEFAULT, sync,
                    new SseCommitNotifier(client), uiThreadGuard())
                    .withAdmission(admission, EditActivity.NONE)
                    .whileSyncing(() -> syncing.test(node.projectId()));
            updater.addListener(this::onAutoUpdate);
            updater.start();
            return new Watch(updater, sync, space);
        } catch (RuntimeException failed) {
            // A project that cannot be opened or subscribed is simply left unwatched (retried on the next resync).
            return null;
        }
    }

    /**
     * Back on the lock after a background {@link #startWatch}: publish the watch, unless the world moved on while it
     * was opening (turned off, disconnected, reconnected to a different connection, or the project is no longer
     * checked out) — in which case the freshly-built watch is closed rather than leaked.
     */
    private synchronized void finishWatch(String projectId, RepositoryHttpClient client, Watch watch) {
        starting.remove(projectId);
        if (watch == null) {
            return; // open/subscribe failed — the next resync retries
        }
        World now = world.current();
        if (now != null && now.client() == client && isCheckedOut(now, projectId) && !watches.containsKey(projectId)) {
            watches.put(projectId, watch);
        } else {
            watch.updater().close();
        }
    }

    private static boolean isCheckedOut(World world, String projectId) {
        return world.serverProjects().stream()
                .anyMatch(n -> n.projectId().equals(projectId) && n.state() != ProjectState.LOCAL);
    }

    private void stopAll() {
        starting.clear(); // any in-flight starts self-discard in finishWatch (world is now null/changed)
        watches.values().forEach(watch -> watch.updater().close());
        watches.clear();
    }

    /**
     * Whether {@code projectId} has a live watch: its space is open and its subscription is connected, so a commit
     * made from now on reaches it. Watches are set up off the writer loop after a {@link #resync()}, and an
     * {@link AutoUpdater} does not catch up on commits made before it subscribed, so a caller that wants a remote
     * commit to be seen (a test playing the other client, a host showing "live") waits for this first. Read-only.
     */
    public boolean isWatching(String projectId) {
        return watches.containsKey(projectId);
    }

    /**
     * Re-attempt a deferred auto-update for one project if the admission gate has since opened. Returns at once: the
     * attempt fetches, so it runs on this manager's own thread and only its apply comes back through the host's
     * executor. Called from the writer loop, it used to make that round trip there.
     */
    public void retryDeferred(String projectId) {
        Watch watch = watches.get(projectId);
        if (watch != null) {
            retrier.execute(() -> watch.updater().retryDeferred());
        }
    }

    /** Re-attempt every project's deferred auto-update (each re-checks admission, so still-dirty ones stay held). */
    public void retryDeferredAll() {
        for (Watch watch : watches.values()) {
            retrier.execute(() -> watch.updater().retryDeferred());
        }
    }

    /** Fires on the notifier delivery thread after an update attempt; marshal the reaction onto the writer loop. */
    private void onAutoUpdate(AutoUpdateEvent event) {
        ui.async(() -> react(event));
    }

    private void react(AutoUpdateEvent event) {
        if (event.isDeferred()) {
            // The admission policy held the update back (the user is mid-edit); nothing was applied and nothing to
            // refresh. It re-attempts when the editing state quiets (a local commit/revert, via retryDeferred).
            return;
        }
        if (event.isConflict()) {
            status.markConflicted(event.projectId()); // badge it until the merge resolves
            // An automatic per-project policy resolves the conflict headlessly (recorded in the merge audit trail);
            // the default ASK — or a policy that declines/aborts — falls back to the interactive merge UI.
            if (!resolveByPolicy(event.projectId())) {
                Watch watch = watches.get(event.projectId());
                if (watch != null && reactions.openMergeWizard(event.projectId(), watch.sync(), watch.space())) {
                    status.clearConflicted(event.projectId()); // the merge was resolved and applied
                }
            }
        } else if (event.wasApplied()) {
            status.clearConflicted(event.projectId()); // a clean auto-update leaves no conflict
        }
        // Refresh regardless: an applied update advances the host's views; a conflict may have moved the server head.
        reactions.refreshViews();
        if (event.wasApplied() || event.isConflict()) {
            reactions.reloadEditors(event.projectId()); // re-materialize open editors from the advanced project space
        }
    }

    /**
     * Apply {@code projectId}'s automatic conflict policy to the pending conflict. Returns {@code true} when the policy
     * resolved it — the caller then skips the interactive merge UI. An ASK project, a missing watch, or a policy that
     * declines/aborts returns {@code false} so the merge UI opens as before.
     */
    private boolean resolveByPolicy(String projectId) {
        if (!conflicts.isAutomatic(projectId)) {
            return false;
        }
        Watch watch = watches.get(projectId);
        if (watch == null) {
            return false;
        }
        String base = watch.space().baseVersion().value();
        if (conflicts.resolve(projectId, watch.sync(), base)) {
            status.clearConflicted(projectId); // the policy resolved and applied the merge
            return true;
        }
        return false; // policy declined / merge aborted — fall back to the interactive UI
    }

    /** A guard that runs the update through the injected {@link UiExecutor}, serializing it with editing. */
    private UpdateGuard uiThreadGuard() {
        return ui::sync;
    }

    /** Stop every watcher, detach nothing (the host owns the listeners), and release the background opener. */
    @Override
    public synchronized void close() {
        opener.shutdownNow(); // stop the background watch-opener; in-flight opens are abandoned
        retrier.shutdownNow(); // a retry not yet started is dropped; the next remote commit triggers another
        stopAll();
    }
}
