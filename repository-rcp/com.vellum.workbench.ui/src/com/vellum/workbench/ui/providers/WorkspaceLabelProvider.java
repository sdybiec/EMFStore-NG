package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SyncEngineService;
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
                return base; // a LOCAL project has nothing to synchronize — no sync badge, no presence
            }
            // The SyncEngine (Phase 3) combines the live pending state with connectivity and the transient
            // syncing/conflicted signals into the badge — Modified / Offline / Syncing… / Conflict.
            ProjectSyncStatus status = SyncEngineService.get()
                    .status(project.projectId(), project.hasUncommittedChanges());
            String label = status.isSynced() ? base : base + "  — " + status.label();
            // Ephemeral presence (Phase 5): who else is editing this project right now. Empty when presence is off.
            java.util.List<String> peers = PresenceService.get().peersIn(project.projectId());
            if (!peers.isEmpty()) {
                label += "  · also here: " + String.join(", ", peers);
            }
            return label;
        }
        if (element instanceof StructuredEntry entry) {
            String name = entry.node().name();
            // Per-element presence: who else is on this exact structure node right now (peers minus self). Only server
            // projects have presence; a purely local one has no channel. Empty (the quiet default) adds nothing.
            if (entry.project().state().isOnServer()) {
                java.util.List<String> here =
                        PresenceService.get().peersAt(entry.project().projectId(), entry.node().id());
                if (!here.isEmpty()) {
                    name += "  · also here: " + String.join(", ", here);
                }
            }
            return name;
        }
        if (element instanceof LoadingNode) {
            return "Loading…"; // shown while the project space is materialized on a background thread
        }
        return String.valueOf(element);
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
