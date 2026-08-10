package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Auto-updates a checked-out project when someone else commits (spec: real-time updates). It watches a project's
 * branch through the {@link RemoteCommitNotifier}; on a remote {@code VersionEvent} it runs the project's
 * {@link SyncGateway#update()} through an {@link UpdateGuard} and reports the outcome to listeners.
 *
 * <p>It never merges silently: {@code update()} applies non-conflicting incoming changes and, when local pending
 * edits conflict, returns {@code CONFLICT} with the workspace untouched — the {@link AutoUpdateEvent} carries that
 * so the UI can open the Merge Wizard. SWT-free and headless-testable; the workbench supplies an
 * {@link UpdateGuard} that marshals onto the UI thread and suspends the change recorder.
 */
public final class AutoUpdater implements AutoCloseable {

    private final String projectId;
    private final String branch; // null ⇒ any branch
    private final SyncGateway gateway;
    private final RemoteCommitNotifier notifier;
    private final UpdateGuard guard;
    private final List<AutoUpdateListener> listeners = new CopyOnWriteArrayList<>();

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
        UpdateResult result = guard.applyUpdate(gateway::update);
        AutoUpdateEvent updated = new AutoUpdateEvent(projectId, event, result);
        for (AutoUpdateListener listener : listeners) {
            listener.onAutoUpdate(updated);
        }
    }
}
