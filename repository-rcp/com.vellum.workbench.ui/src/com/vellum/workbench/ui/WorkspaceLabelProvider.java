package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * Labels and shared icons for the Model Explorer (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7):
 * projects show their name and lifecycle state, plus a {@linkplain ProjectSyncStatus sync-status badge}
 * (ADR&nbsp;0006, Phase&nbsp;2) — <em>Modified</em>, <em>Offline</em>, <em>Syncing…</em>, <em>Conflict</em> — derived
 * from the project's pending changes and the workspace-wide {@link ConnectivityMonitor}; a synced project (the quiet
 * default) and a purely local project carry no badge. Folders and models show their reserved-structure name.
 */
public final class WorkspaceLabelProvider extends LabelProvider {

    @Override
    public String getText(Object element) {
        if (element instanceof ProjectNode project) {
            String base = project.localName() + " [" + project.state() + "]";
            if (!project.state().isOnServer()) {
                return base; // a LOCAL project has nothing to synchronize — no sync badge
            }
            // Phase 2 derives Modified/Offline/Synced from pending + connectivity; the conflicted/syncing signals
            // arrive with the SyncEngine (Phase 3), so they are false here for now.
            ProjectSyncStatus status = ProjectSyncStatus.of(
                    project.hasUncommittedChanges(), false, false, currentConnectivity());
            return status.isSynced() ? base : base + "  — " + status.label();
        }
        if (element instanceof StructuredEntry entry) {
            return entry.node().name();
        }
        if (element instanceof LoadingNode) {
            return "Loading…"; // shown while the project space is materialized on a background thread
        }
        return String.valueOf(element);
    }

    /** The current workspace-wide reachability, or {@code null} (treated as online) when not connected. */
    private static ConnectivityMonitor.Connectivity currentConnectivity() {
        ConnectivityMonitor monitor = WorkbenchSession.connectivityMonitor();
        return monitor == null ? null : monitor.state();
    }

    @Override
    public Image getImage(Object element) {
        ISharedImages images = PlatformUI.getWorkbench().getSharedImages();
        if (element instanceof ProjectNode) {
            return images.getImage(ISharedImages.IMG_OBJ_FOLDER);
        }
        if (element instanceof StructuredEntry entry) {
            String key = entry.node().kind() == NodeKind.FOLDER
                    ? ISharedImages.IMG_OBJ_FOLDER
                    : ISharedImages.IMG_OBJ_ELEMENT;
            return images.getImage(key);
        }
        return null;
    }
}
