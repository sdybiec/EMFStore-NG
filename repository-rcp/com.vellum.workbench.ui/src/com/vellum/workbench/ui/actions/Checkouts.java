package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import com.humanfactor.emf.repository.clientkit.repo.WorkspaceActions;
import com.vellum.rcp.ui.BackgroundWork;
import com.vellum.workbench.ui.ModelRepositoriesView;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Checkout wiring for the M4 Model Repositories actions (drill-down {@code vellum-rcp-share-checkout.md} §7.3): the
 * workbench half — {@link Shell}/{@link HandlerUtil} selection resolution and the checkout progress dialog. The
 * SWT-free durable-checkout and metamodel-distribution logic lives in the kit ({@link WorkspaceView#checkout},
 * {@link WorkspaceActions}); this only resolves the selection, performs the transport {@code checkout}, and hands the
 * result over.
 */
final public class Checkouts {

    private Checkouts() {
    }

    /** The project row selected in the Model Repositories view, or {@code null} when nothing suitable is selected. */
    public static RemoteProjectEntry selectedEntry(ExecutionEvent event) {
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (selection instanceof IStructuredSelection structured
                && structured.getFirstElement() instanceof RemoteProjectEntry entry) {
            return entry;
        }
        return null;
    }

    /** The project id selected in the Model Repositories view, or {@code null} when nothing suitable is selected. */
    public static String selectedProjectId(ExecutionEvent event) {
        RemoteProjectEntry entry = selectedEntry(event);
        return entry == null ? null : entry.projectId();
    }

    /**
     * The session of the server that owns the selected project (P2 multi-server) — so a Checkout/Delete acts on the
     * right server root, not merely the active one. Resolves through the view by the selected entry; falls back to the
     * active session when nothing is selected (e.g. a global command) or the owner cannot be resolved.
     */
    public static RepositorySession sessionFor(ExecutionEvent event) {
        RepositorySession owner = ModelRepositoriesView.sessionFor(selectedEntry(event));
        return owner != null ? owner : WorkbenchSession.repositorySession();
    }

    /**
     * Whether any workspace project was checked out from the server at {@code host} — the Remove-Server guard (P3).
     * Delegates to the kit primitive ({@link WorkspaceActions#checkedOutFrom}).
     */
    public static boolean checkedOutFrom(WorkspaceView workspace, String host) {
        return WorkspaceActions.checkedOutFrom(workspace, host);
    }

    /**
     * Checks {@code projectId} out at {@code branch} into the workspace (replacing any prior checkout of the same
     * project), reporting the outcome. One workspace node per project — a branch checkout repoints it.
     *
     * <p>Call this from the display thread: the network half runs behind a modal dialog through
     * {@link BackgroundWork}, and the halves are split exactly where {@code BackgroundWork}'s own note says to
     * split them. The transport checkout and the metamodel fetch are a server round trip and go behind the dialog;
     * {@link WorkspaceView#checkout} <b>mutates the workspace model</b>, which the single-writer contract
     * serializes with editing on this thread, so it stays here — the same division Update and Sync already make.
     */
    public static void checkout(Shell shell, RepositorySession session, String projectId, String branch) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Checkout", "The workspace is not ready yet.");
            return;
        }
        try {
            CheckoutResult result = BackgroundWork.run(shell, "Checking out " + projectId + "…", () -> {
                CheckoutResult fetched = session.client().checkout(projectId, branch);
                ensureMetamodel(session, projectId); // documented callable off the UI thread, and a round trip too
                return fetched;
            });
            ServerRef origin = session.connection().server().ref();
            workspace.checkout(projectId, projectId, result, origin);
            MessageDialog.openInformation(shell, "Checkout",
                    "Checked out " + projectId + " (" + branch + ") at " + result.version().value() + ".");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Checkout failed",
                    "Could not check out " + projectId + ".\n\n" + failed.getMessage());
        }
    }

    /**
     * Ensures the workbench has the checked-out project's metamodel (Option B(i)) — delegates to the kit primitive
     * ({@link WorkspaceActions#ensureMetamodel}). Best-effort; callable off the UI thread. {@link #checkout} invokes it
     * between the transport checkout and the workspace materialization.
     */
    public static void ensureMetamodel(RepositorySession session, String projectId) {
        WorkspaceActions.ensureMetamodel(session.client(), projectId);
    }
}
