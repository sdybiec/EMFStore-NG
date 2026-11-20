package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.PendingUpdate;
import com.humanfactor.emf.repository.client.StaleUpdateException;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

/**
 * Auto-updates a checked-out project when someone else commits (spec: real-time updates). It watches a project's
 * branch through the {@link RemoteCommitNotifier}; on a remote {@code VersionEvent} it fetches the incoming span on the
 * thread it was called on, applies it through an {@link UpdateGuard}, and reports the outcome to listeners.
 *
 * <p>It never merges silently: {@code update()} applies non-conflicting incoming changes and, when local pending
 * edits conflict, returns {@code CONFLICT} with the workspace untouched — the {@link AutoUpdateEvent} carries that
 * so the UI can open the Merge Wizard. SWT-free and headless-testable; the workbench supplies an
 * {@link UpdateGuard} that marshals onto the UI thread and suspends the change recorder.
 *
 * <p><b>Admission (offline-client spec §10.4).</b> Before it touches the model the updater asks an {@link UpdateAdmission} whether
 * now is a good moment. The default {@link UpdateAdmission#applyImmediately()} always says yes (the historical
 * behaviour); {@link DeferWhileDirtyGuard} / {@link IdleOnlyGuard} say no while the user is mid-edit, so the update is
 * <em>deferred</em> (a {@link AutoUpdateEvent#isDeferred() deferred} event fires, nothing is applied) and remembered.
 * {@link #retryDeferred()} re-attempts it once the editing state quiets — the workbench calls it after a local commit
 * or revert, and on an idle re-check. Only the latest deferred trigger is kept; a burst of peer commits collapses to
 * one catch-up update, which is what a single {@code update()} does anyway.
 */
public final class AutoUpdater implements AutoCloseable {

    private final String projectId;
    private final String branch; // null ⇒ any branch
    private final SyncGateway gateway;
    private final RemoteCommitNotifier notifier;
    private final UpdateGuard guard;
    private final List<AutoUpdateListener> listeners = new CopyOnWriteArrayList<>();

    private volatile UpdateAdmission admission = UpdateAdmission.applyImmediately();
    private volatile EditActivity activity = EditActivity.NONE;
    private volatile BooleanSupplier syncing = () -> false;

    private final Object deferralLock = new Object();
    private VersionEvent deferredTrigger; // non-null ⇒ an update is held back awaiting the admission gate

    private AutoCloseable subscription;

    public AutoUpdater(String projectId, String branch, SyncGateway gateway, RemoteCommitNotifier notifier) {
        this(projectId, branch, gateway, notifier, UpdateGuard.direct());
    }

    public AutoUpdater(String projectId, String branch, SyncGateway gateway, RemoteCommitNotifier notifier,
                       UpdateGuard guard) {
        this.projectId = Objects.requireNonNull(projectId, "projectId");
        this.branch = branch;
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.guard = Objects.requireNonNull(guard, "guard");
    }

    /**
     * Sets the admission policy (offline-client spec §10.4) and the editor activity it weighs. Fluent, so it composes with
     * {@code new AutoUpdater(...).withAdmission(...).start()}. Passing {@link UpdateAdmission#applyImmediately()}
     * restores the historical apply-on-arrival behaviour.
     */
    public AutoUpdater withAdmission(UpdateAdmission admission, EditActivity activity) {
        this.admission = Objects.requireNonNull(admission, "admission");
        this.activity = Objects.requireNonNull(activity, "activity");
        return this;
    }

    /**
     * Holds every update while {@code inFlight} says this project's own commit, update or sync is talking to the
     * server, whatever the admission policy, and lets {@link #retryDeferred()} run it once that is over.
     *
     * <p>Not an admission policy, because it is not a preference. A commit announces itself to every watcher,
     * including the one in the client that made it, and the announcement can arrive while the commit is still in
     * flight. An update run then fetches against the base the commit is about to move: if the commit lands first the
     * apply refuses ("the workspace moved … fetch again"), and if it lands second the update brings the user's own
     * commit back as an incoming change. The workbench saw the first, as an unhandled event-loop exception after
     * moving writers and committing. The host owns the signal, because only the host knows when its own server
     * conversations start and end.
     */
    public AutoUpdater whileSyncing(BooleanSupplier inFlight) {
        this.syncing = Objects.requireNonNull(inFlight, "inFlight");
        return this;
    }

    /** Begin watching for remote commits. Idempotent. */
    public AutoUpdater start() {
        if (subscription == null) {
            subscription = notifier.watch(projectId, this::onRemoteCommit);
        }
        return this;
    }

    public void addListener(AutoUpdateListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeListener(AutoUpdateListener listener) {
        listeners.remove(listener);
    }

    /** True while a remote commit is held back awaiting the admission gate (nothing applied yet). */
    public boolean hasDeferredUpdate() {
        synchronized (deferralLock) {
            return deferredTrigger != null;
        }
    }

    /**
     * Re-attempt a deferred update if the admission gate now opens. Called by the workbench when the local editing
     * state may have quieted — after a commit or revert, or on an idle re-check. A no-op when nothing is deferred or
     * the gate is still closed.
     */
    public void retryDeferred() {
        VersionEvent trigger;
        synchronized (deferralLock) {
            trigger = deferredTrigger;
        }
        if (trigger != null) {
            attempt(trigger);
        }
    }

    @Override
    public void close() {
        if (subscription != null) {
            try {
                subscription.close();
            } catch (Exception ignored) {
                // best-effort unsubscribe
            }
            subscription = null;
        }
    }

    private void onRemoteCommit(VersionEvent event) {
        if (!projectId.equals(event.projectId())) {
            return; // not our project
        }
        if (branch != null && !branch.equals(event.branch())) {
            return; // a different branch
        }
        attempt(event);
    }

    /**
     * Apply the update for {@code trigger}, or defer it if the admission gate is closed. The apply runs outside the
     * deferral lock (it may marshal to the UI thread through the guard), so a concurrent {@link #retryDeferred()} from
     * the UI thread cannot deadlock; the worst case is two applies racing, and the second finds nothing to update.
     */
    private void attempt(VersionEvent trigger) {
        if (syncing.getAsBoolean() || !admits()) {
            defer(trigger);
            return;
        }
        synchronized (deferralLock) {
            deferredTrigger = null; // we are about to apply; clear any pending deferral for this project
        }
        UpdateResult result = fetchAndApply();
        if (result == null) {
            defer(trigger);
            return;
        }
        fire(new AutoUpdateEvent(projectId, trigger, result));
    }

    /** How many times a fetch the base outran is fetched again before the update is held for the next retry. */
    static final int FETCHES = 3;

    /**
     * Fetches on this thread and passes only the apply through the guard, or returns {@code null} when the update is
     * held: a sync started, or the base kept moving under the fetch.
     *
     * <p><b>Why the guard no longer gets the whole update.</b> It used to, and the workbench's guard marshals onto the
     * display thread, so every automatic update made its server round trip there, freezing the workbench for the
     * length of it. That was also what made the window in which a commit could move the base wide enough to hit. The
     * scan of display-thread network calls could not see it, because the guard received a method reference; it saw
     * the lambda that replaced it. The manual Update already divides it this way.
     *
     * <p><b>A moved base is now an ordinary outcome.</b> With the fetch and the apply on two threads, a commit can
     * start and finish between them, so the base can move without any sync being in flight at the moment of the
     * apply. The controller refuses that ({@link StaleUpdateException}) and the answer is to fetch again, a bounded
     * number of times. A gateway that cannot separate the two halves, a test double or a reduced binding, says so by
     * its default methods, and gets the whole update through the guard as before.
     */
    private UpdateResult fetchAndApply() {
        for (int fetch = 1; ; fetch++) {
            PendingUpdate fetched;
            try {
                fetched = gateway.fetchUpdate();
            } catch (UnsupportedOperationException cannotSeparate) {
                return guard.applyUpdate(() -> syncing.getAsBoolean() ? null : gateway.update());
            }
            try {
                // Asked again where the apply runs: the guard may marshal onto a UI thread, and a commit can start
                // there after the check in attempt. Null means held, and nothing was applied.
                return guard.applyUpdate(() -> syncing.getAsBoolean()
                        ? null : gateway.applyUpdate(fetched, ProgressSink.NONE));
            } catch (StaleUpdateException moved) {
                if (fetch == FETCHES) {
                    return null;
                }
            }
        }
    }

    private void defer(VersionEvent trigger) {
        synchronized (deferralLock) {
            deferredTrigger = trigger; // keep only the latest; a catch-up update subsumes the earlier ones
        }
        fire(new AutoUpdateEvent(projectId, trigger, null)); // deferred — nothing applied
    }

    /** Consult the admission policy with the current pending/editor signals. */
    private boolean admits() {
        boolean localDirty = !gateway.pendingCanonized().isEmpty();
        return admission.admits(new UpdateAdmission.Signals(
                localDirty, activity.compositeOpen(), activity.millisSinceLastEdit()));
    }

    private void fire(AutoUpdateEvent event) {
        for (AutoUpdateListener listener : listeners) {
            listener.onAutoUpdate(event);
        }
    }
}
