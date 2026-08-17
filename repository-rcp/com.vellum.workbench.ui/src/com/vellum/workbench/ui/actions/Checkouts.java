package com.vellum.workbench.ui.actions;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.WorkspaceModel;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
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
 * Shared checkout wiring for the M4 Model Repositories actions (drill-down {@code vellum-rcp-share-checkout.md}
 * §7.3): resolves the selected server project and materializes a checkout into the local {@link WorkspaceModel} so
 * the Model Explorer shows it and the M5/M6/M9/M2 flows have something to act on. The durable-checkout logic lives
 * in the kit ({@link WorkspaceModel#checkout}); this only performs the transport {@code checkout} and hands the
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
     * Origin is tracked per {@code ServerRef} (host-scoped), so this is conservative for two servers sharing a host:
     * it reports {@code true} while any checkout from that host exists.
     */
    public static boolean checkedOutFrom(WorkspaceModel workspace, String host) {
        if (workspace == null || host == null) {
            return false;
        }
        for (ProjectNode node : workspace.projects()) {
            ServerRef origin = node.handle().origin();
            if (origin != null && host.equals(origin.serverId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks {@code projectId} out at {@code branch} into the workspace (replacing any prior checkout of the same
     * project), reporting the outcome. One workspace node per project — a branch checkout repoints it.
     */
    public static void checkout(Shell shell, RepositorySession session, String projectId, String branch) {
        WorkspaceModel workspace = WorkbenchSession.workspaceModel();
        if (workspace == null || !workspace.isLoaded()) {
            MessageDialog.openError(shell, "Checkout", "The workspace is not ready yet.");
            return;
        }
        try {
            CheckoutResult result = session.client().checkout(projectId, branch);
            ServerRef origin = session.connection().server().ref();
            workspace.checkout(projectId, projectId, result, origin);
            MessageDialog.openInformation(shell, "Checkout",
                    "Checked out " + projectId + " (" + branch + ") at " + result.version().value() + ".");
        } catch (RuntimeException failed) {
            MessageDialog.openError(shell, "Checkout failed",
                    "Could not check out " + projectId + ".\n\n" + failed.getMessage());
        }
    }
}
