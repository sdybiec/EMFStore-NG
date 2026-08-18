package com.vellum.workbench.ui.services;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.ProjectState;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.merge.MergeSession;
import com.humanfactor.emf.repository.clientkit.merge.PolicyMerge;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdateEvent;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.clientkit.realtime.DeferWhileDirtyGuard;
import com.humanfactor.emf.repository.clientkit.realtime.EditActivity;
import com.humanfactor.emf.repository.clientkit.realtime.SseCommitNotifier;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateAdmission;
import com.humanfactor.emf.repository.clientkit.realtime.UpdateGuard;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.version.Branch;
import com.vellum.workbench.ui.HistoryBrowserView;
import com.vellum.workbench.ui.ModelExplorerView;
import com.vellum.workbench.ui.dialogs.MergeWizard;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.providers.WorkspaceModelEditor;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchContext;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IEditorReference;
import org.eclipse.ui.IViewPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;

/**
 * Realtime auto-update wiring for the running workbench (spec: event-based real-time updates; drill-down mirror of
 * the kit's {@code realtime} package). While a user is connected, this keeps one {@link AutoUpdater} per checked-out
 * project — each subscribed to the server's version-event SSE stream via {@link SseCommitNotifier} — so a commit made
 * by another client is pulled automatically. It follows the {@link WorkbenchSession session} and the
 * {@link WorkspaceModel workspace}: watchers start when a project becomes checked out under a live connection and stop
 * on disconnect or when the project goes away.
 *
 * <p>The update itself runs on the UI thread (an {@link UpdateGuard} marshals it there, serializing it with editing),
 * and the reaction — refreshing the History Browser and Model Explorer, or opening the Merge Wizard on a conflict —
 * is marshaled onto the UI thread too. It never merges silently: a {@code CONFLICT} leaves the workspace untouched and
 * hands off to the same {@link MergeWizard} the manual Update uses. The {@link WorkbenchAdvisor} starts it at
 * {@code postStartup} and stops it at {@code preShutdown}.
 */
public final class AutoUpdateService {

    private static volatile AutoUpdateService instance;

    /** One live watcher per project: the updater plus the gateway/space a conflict hands to the Merge Wizard. */
    private record Watch(AutoUpdater updater, SyncGateway sync, ProjectSpace space) {
    }

    private final WorkbenchContext context;
    private final Map<String, Watch> watches = new ConcurrentHashMap<>();
    // Project ids whose watch is being set up on the background opener — so resync does not schedule a second start
    // for the same project while its (potentially slow) open() is in flight.
    private final Set<String> starting = ConcurrentHashMap.newKeySet();
    // Opening a project materializes its whole model snapshot; resync runs on the UI thread (postStartup, Connect,
    // workspace events), so the open must not happen there. A single daemon thread serializes the opens (they are
    // I/O-bound) and never keeps the workbench alive.
    private final ExecutorService opener = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vellum-autoupdate-open");
        t.setDaemon(true);
        return t;
    });
    private final Runnable sessionListener = this::resync;
    // A local model change may have opened the admission gate (a commit/revert cleared the pending edits), so re-attempt
    // any deferred auto-update before reconciling the watch set. retryDeferred re-checks admission, so a change that
    // leaves the project still dirty just leaves it deferred.
    private final com.humanfactor.emf.repository.clientkit.WorkspaceListener workspaceListener = event -> {
        retryDeferredAll();
        resync();
    };
    private boolean started;
    private boolean enabled = true; // the realtime toggle; when false no watchers run

    /** Injects the session context this service follows (the workbench installs one; a test passes its own). */
    public AutoUpdateService(WorkbenchContext context) {
        this.context = Objects.requireNonNull(context, "context");
    }

    /** The workbench-wide singleton, bootstrapped over the installed {@link WorkbenchContext} on first use. */
    public static AutoUpdateService get() {
        AutoUpdateService local = instance;
        if (local == null) {
            synchronized (AutoUpdateService.class) {
                local = instance;
                if (local == null) {
                    local = new AutoUpdateService(WorkbenchSession.current());
                    instance = local;
                }
            }
        }
        return local;
    }

    /** Whether realtime auto-update is currently on (the toggle state). */
    public synchronized boolean isEnabled() {
        return enabled;
    }

    /**
     * Turn realtime auto-update on or off (the {@code Vellum ▸ Real-time Updates} toggle). Off closes every live
     * watcher; on re-establishes watchers for the checked-out projects under the current connection. Persisted by the
     * toggle handler so the choice survives a restart.
     */
    public synchronized void setEnabled(boolean enabled) {
        if (this.enabled == enabled) {
            return;
        }
        this.enabled = enabled;
        resync();
    }

    /** Begin following the session and workspace, and watch whatever is already checked out. Idempotent. */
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

    /** Stop every watcher and detach the listeners. Idempotent. */
    public synchronized void shutdown() {
        started = false;
        context.removeSessionListener(sessionListener);
        WorkspaceModel workspace = context.workspaceModel();
        if (workspace != null) {
            workspace.removeListener(workspaceListener);
        }
        opener.shutdownNow(); // stop the background watch-opener; in-flight opens are abandoned (process is going down)
        starting.clear();
        watches.values().forEach(watch -> watch.updater().close());
        watches.clear();
    }

    /** Reconcile the live watchers with the currently checked-out projects under the current connection. */
    private synchronized void resync() {
        RepositorySession session = context.repositorySession();
        WorkspaceModel workspace = context.workspaceModel();
        if (!enabled || session == null || workspace == null || !workspace.isLoaded()) {
            stopAll(); // toggled off, disconnected, or no workspace: nothing to watch
            return;
        }
        Set<String> wanted = new HashSet<>();
        for (ProjectNode node : workspace.projects()) {
            if (node.state() == ProjectState.LOCAL) {
                continue; // a purely local project has no server to watch
            }
            wanted.add(node.projectId());
            // Set up the watch off the UI thread — its open() may materialize a large model. Gate on `starting` so a
            // repeated resync does not schedule the same project twice while its open is in flight.
            if (!watches.containsKey(node.projectId()) && starting.add(node.projectId())) {
                RepositorySession forThisStart = session;
                opener.execute(() -> finishWatch(node.projectId(), forThisStart, startWatch(forThisStart, node)));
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

    /** Opens the project and subscribes — off the UI thread. Returns {@code null} if either step fails. */
    private Watch startWatch(RepositorySession session, ProjectNode node) {
        try {
            ProjectSpace space = node.open(); // the costly step; safe off the UI thread (ProjectNode.open is synchronized)
            SyncGateway sync = new ControllerSyncGateway(session.client(), space);
            AutoUpdater updater = new AutoUpdater(node.projectId(), Branch.DEFAULT, sync,
                    new SseCommitNotifier(session.client()), uiThreadGuard())
                    .withAdmission(admissionFromPreferences(), EditActivity.NONE);
            updater.addListener(this::onAutoUpdate);
            updater.start();
            return new Watch(updater, sync, space);
        } catch (RuntimeException failed) {
            // A project that cannot be opened or subscribed is simply left unwatched (retried on the next resync).
            return null;
        }
    }

    /**
     * Back on the service lock after a background {@link #startWatch}: publish the watch, unless the world moved on
     * while it was opening (toggled off, disconnected, reconnected to a different session, or the project is no longer
     * checked out) — in which case the freshly-built watch is closed rather than leaked.
     */
    private synchronized void finishWatch(String projectId, RepositorySession session, Watch watch) {
        starting.remove(projectId);
        if (watch == null) {
            return; // open/subscribe failed — the next resync retries
        }
        if (enabled && context.repositorySession() == session && isCheckedOut(projectId)
                && !watches.containsKey(projectId)) {
            watches.put(projectId, watch);
        } else {
            watch.updater().close();
        }
    }

    /** True when {@code projectId} is still a server-backed (non-LOCAL) project in the current workspace. */
    private boolean isCheckedOut(String projectId) {
        WorkspaceModel workspace = context.workspaceModel();
        return workspace != null && workspace.projects().stream()
                .anyMatch(n -> n.projectId().equals(projectId) && n.state() != ProjectState.LOCAL);
    }

    private void stopAll() {
        starting.clear(); // any in-flight starts self-discard in finishWatch (session is now null/changed)
        watches.values().forEach(watch -> watch.updater().close());
        watches.clear();
    }

    /**
     * The realtime admission policy (ADR&nbsp;0006 §10.4), from the preference. {@code defer} holds an incoming update
     * back while the project has uncommitted edits (it re-attempts on the next commit/revert); the default applies
     * immediately, the historical behaviour. Idle-only lives in the kit but is not offered here yet — it needs the
     * editor to report last-edit times, which this build does not wire.
     */
    private static UpdateAdmission admissionFromPreferences() {
        String mode = VellumPreferences.store().getString(VellumPreferences.REALTIME_ADMISSION);
        return "defer".equals(mode) ? new DeferWhileDirtyGuard() : UpdateAdmission.applyImmediately();
    }

    /** Re-attempt a deferred auto-update for one project if the admission gate has since opened. UI-thread. */
    public void retryDeferred(String projectId) {
        Watch watch = watches.get(projectId);
        if (watch != null) {
            watch.updater().retryDeferred();
        }
    }

    /** Re-attempt every project's deferred auto-update (each re-checks admission, so still-dirty ones stay held). */
    private void retryDeferredAll() {
        watches.values().forEach(watch -> watch.updater().retryDeferred());
    }

    /** Fires on the SSE delivery thread after an update attempt; marshal the UI reaction onto the display thread. */
    private void onAutoUpdate(AutoUpdateEvent event) {
        Display display = display();
        if (display == null || display.isDisposed()) {
            return;
        }
        display.asyncExec(() -> react(event));
    }

    private void react(AutoUpdateEvent event) {
        if (event.isDeferred()) {
            // The admission policy held the update back (the user is mid-edit); nothing was applied and nothing to
            // refresh. It re-attempts when the editing state quiets (a local commit/revert, via retryDeferred).
            return;
        }
        if (event.isConflict()) {
            SyncEngineService.get().markConflicted(event.projectId()); // badge it until the merge resolves
            // Phase 4: an automatic per-project policy resolves the conflict headlessly (recorded in the merge audit
            // trail); the default ASK — or a policy that declines/aborts — falls back to the interactive Merge Wizard.
            if (!resolveByPolicy(event.projectId())) {
                openMergeWizard(event.projectId()); // applies the merge on finish, advancing the project space
            }
        } else if (event.wasApplied()) {
            SyncEngineService.get().clearConflicted(event.projectId()); // a clean auto-update leaves no conflict
        }
        // Refresh regardless: an applied update advances History/Explorer; a conflict may have moved the server head.
        refreshViews();
        if (event.wasApplied() || event.isConflict()) {
            reloadEditors(event.projectId()); // re-materialize open editors from the advanced project space
        }
    }

    /**
     * Apply {@code projectId}'s automatic conflict policy to the pending conflict, on the UI thread (so the model
     * mutation serializes with editing). Returns {@code true} when the policy resolved it — the caller then skips the
     * Merge Wizard. An {@link com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy#ASK} project, a missing
     * watch, or a policy that declines/aborts returns {@code false} so the wizard opens as before.
     */
    private boolean resolveByPolicy(String projectId) {
        if (!ConflictPolicyService.get().policyFor(projectId).isAutomatic()) {
            return false;
        }
        Watch watch = watches.get(projectId);
        if (watch == null) {
            return false;
        }
        String base = watch.space().baseVersion().value();
        PolicyMerge.Result resolved = ConflictPolicyService.get().resolve(watch.sync(), projectId, base);
        if (resolved.isResolved()) {
            SyncEngineService.get().clearConflicted(projectId); // the policy resolved and applied the merge
            return true;
        }
        return false; // policy declined / merge aborted — fall back to the interactive wizard
    }

    private void openMergeWizard(String projectId) {
        Watch watch = watches.get(projectId);
        IWorkbenchWindow window = activeWindow();
        if (watch == null || window == null) {
            return;
        }
        Shell shell = window.getShell();
        com.humanfactor.emf.repository.client.workspace.ConflictInbox inbox = watch.sync().conflicts();
        MergeSession merge = new MergeSession(inbox,
                com.humanfactor.emf.repository.clientkit.merge.MergeDescriptions.forInbox(watch.space().project(), inbox));
        if (new WizardDialog(shell, new MergeWizard(projectId, merge, watch.sync())).open()
                == org.eclipse.jface.window.Window.OK) {
            SyncEngineService.get().clearConflicted(projectId); // the merge was resolved and applied
        }
    }

    private void refreshViews() {
        IWorkbenchWindow window = activeWindow();
        if (window == null || window.getActivePage() == null) {
            return;
        }
        IWorkbenchPage page = window.getActivePage();
        IViewPart explorer = page.findView(ModelExplorerView.ID);
        if (explorer instanceof ModelExplorerView view) {
            view.refresh();
        }
        IViewPart history = page.findView(HistoryBrowserView.ID);
        if (history instanceof HistoryBrowserView view) {
            view.refresh();
        }
    }

    /**
     * Re-materialize open editors live-editing {@code projectId} from the current project space — e.g. after a Revert
     * discards the pending edits, so the editor rebuilds from the restored base state. UI-thread.
     */
    public void reloadProjectEditors(String projectId) {
        reloadEditors(projectId);
    }

    /** Re-materialize any open editor that is live-editing {@code projectId} (WorkspaceModelEditor). UI-thread. */
    private void reloadEditors(String projectId) {
        IWorkbenchWindow window = activeWindow();
        if (window == null || window.getActivePage() == null) {
            return;
        }
        for (IEditorReference reference : window.getActivePage().getEditorReferences()) {
            IEditorPart editor = reference.getEditor(false); // don't restore editors that were never opened
            if (editor instanceof WorkspaceModelEditor workspaceEditor) {
                workspaceEditor.reloadIfShowing(projectId);
            }
        }
    }

    /** A guard that runs the update on the UI thread, serializing it with editing (drill-down realtime UpdateGuard). */
    private static UpdateGuard uiThreadGuard() {
        return update -> {
            Display display = display();
            if (display == null || display.isDisposed() || Thread.currentThread() == display.getThread()) {
                return update.get();
            }
            UpdateResult[] box = new UpdateResult[1];
            display.syncExec(() -> box[0] = update.get());
            return box[0];
        };
    }

    private static Display display() {
        Display current = Display.getCurrent();
        return current != null ? current : Display.getDefault();
    }

    private static IWorkbenchWindow activeWindow() {
        if (!PlatformUI.isWorkbenchRunning()) {
            return null;
        }
        return PlatformUI.getWorkbench().getActiveWorkbenchWindow();
    }
}
