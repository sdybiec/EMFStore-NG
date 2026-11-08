package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.progress.ProgressSink;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.handlers.ShareHandler;
import com.vellum.workbench.ui.session.RepositorySession;
import org.eclipse.swt.widgets.Shell;

/**
 * The workbench Share adapter (M4; drill-down {@code vellum-rcp-share-checkout.md} §4): a thin binding over the
 * headless {@link WorkspaceActions#shareLocal} primitive so both the interactive {@link ShareHandler} and the
 * sample-onboarding action drive the exact same SDK sequence. Unpacks the view {@link RepositorySession} into the
 * transport client + server connection the primitive needs, and — the one workbench-only step — re-lists the Model
 * Repositories view once the share lands.
 */
public final class ShareActions {

    private ShareActions() {
    }

    /**
     * As {@link #shareLocal}, but with the round trip off the display thread and reporting its progress.
     *
     * <p>This is the form every interactive share uses, and it exists because the three phases of a share belong
     * on different threads — which {@code WorkspaceActions} now says in its own API rather than leaving to a
     * caller to discover. Opening the project space replays its pending log and is model work, so it stays here;
     * the encode and the publish are the round trip and leave; recording the SHARED transition mutates the
     * workspace and comes back.
     *
     * <p><b>A modal round and not a background refresh</b>, for a reason specific to share: the encode reads the
     * whole project, so a concurrent edit would race it. {@code BackgroundWork}'s dialog is the lock on editing
     * that makes the read safe, which is the same argument its own note makes for Update and Sync.
     *
     * <p>And it <b>reports</b> rather than spinning. The counting {@code share} overload exists — it reports the
     * encode element by element — and until now nothing in the workbench passed it a sink; the ledger recorded
     * that as "built and not reachable from the workbench". This is the caller. A project is encoded before its
     * element count is known, so the bar begins indeterminate and resolves once the first batch lands, which is
     * what {@code ProgressSink.counting} is for.
     */
    public static VersionId shareInteractively(Shell shell, RepositorySession session, WorkspaceView workspace,
                                               ProjectSpaceView node, String projectId, String message) {
        WorkspaceActions.SharePlan plan =
                WorkspaceActions.planShare(session.connection(), node, projectId, message, null);
        VersionId root = BackgroundWork.reporting(shell, "Publishing " + projectId + "…",
                sink -> WorkspaceActions.sendShare(session.client(), projectId, plan,
                        ProgressSink.counting("Encoding " + projectId, sink)));
        WorkspaceActions.recordShared(workspace, projectId, plan, root);
        ModelRepositoriesView.refreshAllAsync();
        return root;
    }

    /**
     * Shares {@code node} to {@code session}'s server under {@code projectId} with {@code message} (a default is used
     * when it is blank), records the SHARED transition in {@code workspace}, then refreshes the Model Repositories
     * view so the new server project appears there. Returns the minted root version.
     *
     * <p><b>Runs the whole sequence on the calling thread</b>, which is what a test driving the SDK sequence
     * wants and what no interactive caller should use — {@link #shareInteractively} is theirs. The SWTBot tests
     * are the only callers left, and they call it from inside a UI-thread runnable deliberately: a share that
     * returns before the assertion runs is the point of the test.
     */
    public static VersionId shareLocal(RepositorySession session, WorkspaceView workspace, ProjectSpaceView node,
                                       String projectId, String message) {
        VersionId root = WorkspaceActions.shareLocal(
                session.client(), session.connection(), workspace, node, projectId, message);
        // The server now holds a new project; re-list the Model Repositories view so it appears there too. Safe from
        // any thread (it hops to the UI thread itself) and a no-op when the view is closed or running headless.
        ModelRepositoriesView.refreshAllAsync();
        return root;
    }
}
