package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor.Connectivity;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

/**
 * The offline-first sync coordinator (ADR&nbsp;0006, Phase&nbsp;3). It owns two things the scattered fixes never had a
 * home for:
 *
 * <ol>
 *   <li><b>An outbox that drains on reconnect.</b> When the user commits while the server is unreachable, the commit
 *       cannot land; the workbench {@linkplain #requestPush enqueues the intent} (the project id + the user's log
 *       message) instead of losing it. When the {@link ConnectivityMonitor} returns to {@link Connectivity#ONLINE},
 *       the engine retries each queued commit through the {@link Pusher} — reusing the durable, write-ahead commit
 *       token so a retry is de-duplicated exactly-once. It never <em>invents</em> a commit: it only drains intents the
 *       user already expressed.</li>
 *   <li><b>Per-project sync status.</b> It tracks the transient {@code syncing} and {@code conflicted} signals the
 *       sync flow raises and combines them with a project's pending state and the monitor's reachability into a
 *       {@link ProjectSyncStatus} — the value the Model Explorer badges render (Phase&nbsp;2 fed these {@code false};
 *       this supplies them for real).</li>
 * </ol>
 *
 * <p>SWT-free and headless-testable: the network commit is the injected {@link Pusher} seam, the drain runs on an
 * injected {@link Executor} (a synchronous one in tests), and every transition fires listeners so the UI can refresh.
 * A push that does not land ({@link PushOutcome#FAILED}) stays queued and is retried on the next reconnect; a
 * genuinely conflicting push ({@link PushOutcome#CONFLICT}) leaves the queue and marks the project conflicted for
 * the user to resolve (Merge Wizard), so the engine never loops on a commit that cannot proceed unattended. The
 * split is by <em>what should happen next</em>, not by what went wrong, and the {@link Pusher} owes it that
 * distinction: anything it reports as CONFLICT is taken out of the outbox.
 */
public final class SyncEngine implements AutoCloseable {

    /** The result of attempting to push one project's pending commit. */
    public enum PushOutcome {
        /** The commit landed (or there was nothing left to push — already done). */
        PUSHED,
        /** Nothing pending to push. */
        NOTHING_TO_PUSH,
        /**
         * An incoming change genuinely conflicts with ours — needs a human (a manual update/merge).
         *
         * <p>Reserved for outcomes a retry cannot improve. Losing a race to another client is <em>not</em> one of
         * them and must not be reported here: this outcome takes the push out of the outbox, so using it for
         * contention discards a queued commit the user still expects to land.
         */
        CONFLICT,
        /**
         * The push did not land this time — keep it queued and retry on the next reconnect or heartbeat.
         *
         * <p>Covers both being unable to reach the server and losing a race for the head repeatedly enough to
         * exhaust the drain's rebase budget. The two differ in cause but not in what should happen next: the local
         * work is intact and still the user's, and time is the only thing it needs.
         */
        FAILED
    }

    /** Performs one project's queued commit with the user's original message. Idempotent (durable commit token). */
    @FunctionalInterface
    public interface Pusher {
        PushOutcome push(String projectId, String message);
    }

    private final ConnectivityMonitor monitor;
    private final Pusher pusher;
    private final Executor drainExecutor;

    private final Map<String, String> outbox = new ConcurrentHashMap<>();  // projectId → the user's commit message
    private final Set<String> syncing = ConcurrentHashMap.newKeySet();
    private final Set<String> conflicted = ConcurrentHashMap.newKeySet();
    private final List<BiConsumer<String, ProjectSyncStatus>> listeners = new CopyOnWriteArrayList<>();

    private final AutoCloseable monitorSubscription;
    private volatile AutoCloseable heartbeat;
    private volatile Connectivity lastConnectivity;
    private volatile boolean closed;

    public SyncEngine(ConnectivityMonitor monitor, Pusher pusher, Executor drainExecutor) {
        this.monitor = Objects.requireNonNull(monitor, "monitor");
        this.pusher = Objects.requireNonNull(pusher, "pusher");
        this.drainExecutor = Objects.requireNonNull(drainExecutor, "drainExecutor");
        this.lastConnectivity = monitor.state();
        this.monitorSubscription = monitor.addListener(this::onConnectivityChanged);
    }

    // ---- outbox ----------------------------------------------------------------

    /**
     * Enqueue the user's intent to push {@code projectId} with {@code message} — called when a commit could not reach
     * the server (offline). If already online, drains immediately; otherwise it waits for the reconnect. Re-requesting
     * replaces the pending message.
     */
    public void requestPush(String projectId, String message) {
        if (closed) {
            return;
        }
        outbox.put(Objects.requireNonNull(projectId, "projectId"), message == null ? "" : message);
        fire(projectId);
        if (monitor.isOnline()) {
            drainExecutor.execute(this::drainOutbox);
        }
    }

    /** True while a project has a queued push awaiting connectivity. */
    public boolean isQueued(String projectId) {
        return outbox.containsKey(projectId);
    }

    /** Attempt every queued push while the server is reachable. Safe to call repeatedly; runs on the drain executor. */
    public void drainOutbox() {
        for (Map.Entry<String, String> queued : List.copyOf(outbox.entrySet())) {
            if (closed || !monitor.isOnline()) {
                return; // stop the moment we go offline or shut down; the rest stays queued
            }
            pushOne(queued.getKey(), queued.getValue());
        }
    }

    private void pushOne(String projectId, String message) {
        markSyncing(projectId);
        PushOutcome outcome;
        try {
            outcome = pusher.push(projectId, message);
        } catch (RuntimeException pushFailed) {
            outcome = PushOutcome.FAILED; // transport or unexpected error → keep queued, retry later
        }
        clearSyncing(projectId);
        switch (outcome) {
            case PUSHED, NOTHING_TO_PUSH -> {
                outbox.remove(projectId);
                clearConflicted(projectId);
            }
            case CONFLICT -> {
                outbox.remove(projectId);   // it cannot proceed unattended — hand it to the user
                markConflicted(projectId);
            }
            case FAILED -> {
                // leave it in the outbox; the next reconnect (or a heartbeat recovery) retries it
            }
        }
        fire(projectId);
    }

    // ---- transient per-project signals (manual sync flows call these too) ------

    public void markSyncing(String projectId) {
        if (syncing.add(projectId)) {
            fire(projectId);
        }
    }

    /** Whether a commit, update or push of {@code projectId} is talking to the server now; see {@link #markSyncing}. */
    public boolean isSyncing(String projectId) {
        return syncing.contains(projectId);
    }

    public void clearSyncing(String projectId) {
        if (syncing.remove(projectId)) {
            fire(projectId);
        }
    }

    /** Record that an update left this project with unresolved conflicts (needs the Merge Wizard). */
    public void markConflicted(String projectId) {
        if (conflicted.add(projectId)) {
            fire(projectId);
        }
    }

    /** Clear the conflicted flag once the merge is resolved / a clean commit or update lands. */
    public void clearConflicted(String projectId) {
        if (conflicted.remove(projectId)) {
            fire(projectId);
        }
    }

    // ---- status ----------------------------------------------------------------

    /**
     * The current {@link ProjectSyncStatus} for {@code projectId}, given whether it has pending changes ({@code dirty},
     * supplied by the caller from {@code ProjectSpaceView.hasUncommittedChanges()}). Combines the engine's transient
     * syncing/conflicted signals with the monitor's reachability.
     */
    public ProjectSyncStatus status(String projectId, boolean dirty) {
        return ProjectSyncStatus.of(dirty, conflicted.contains(projectId), syncing.contains(projectId), monitor.state());
    }

    // ---- connectivity ----------------------------------------------------------

    /** Actively re-check reachability now (a "Reconnect" action); a return to ONLINE drains the outbox. */
    public Connectivity reconnectNow() {
        return monitor.checkNow();
    }

    /** Start the connectivity heartbeat (probe only while not ONLINE). The engine stops it on {@link #close()}. */
    public void startHeartbeat(Duration interval) {
        AutoCloseable previous = heartbeat;
        heartbeat = monitor.startHeartbeat(interval);
        close(previous);
    }

    private void onConnectivityChanged(Connectivity now) {
        Connectivity previous = lastConnectivity;
        lastConnectivity = now;
        // A reachability flip changes the status of every project with pending work (Modified ↔ Offline), and of any
        // queued/syncing/conflicted project — refresh them all.
        for (String projectId : interestingProjects()) {
            fire(projectId);
        }
        if (now == Connectivity.ONLINE && previous != Connectivity.ONLINE && !outbox.isEmpty()) {
            drainExecutor.execute(this::drainOutbox);
        }
    }

    private Set<String> interestingProjects() {
        Set<String> all = ConcurrentHashMap.newKeySet();
        all.addAll(outbox.keySet());
        all.addAll(syncing);
        all.addAll(conflicted);
        return all;
    }

    // ---- listeners / lifecycle -------------------------------------------------

    /** Subscribe to per-project status changes (projectId + new status). The handle removes the listener. */
    public AutoCloseable addStatusListener(BiConsumer<String, ProjectSyncStatus> listener) {
        Objects.requireNonNull(listener, "listener");
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    private void fire(String projectId) {
        if (listeners.isEmpty()) {
            return;
        }
        // The engine does not know a project's dirty flag (that lives on the workspace); listeners recompute it. We
        // pass the status as-if-clean here only as a hint — the Model Explorer recomputes from the live pending state.
        ProjectSyncStatus hint = status(projectId, isQueued(projectId));
        for (BiConsumer<String, ProjectSyncStatus> listener : listeners) {
            try {
                listener.accept(projectId, hint);
            } catch (RuntimeException listenerFailed) {
                // a listener must never break the engine
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        close(monitorSubscription);
        close(heartbeat);
        listeners.clear();
    }

    private static void close(AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
                // best-effort
            }
        }
    }
}
