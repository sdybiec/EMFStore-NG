package com.vellum.workbench.ui.providers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.net.ProjectSyncStatus;
import com.vellum.workbench.ui.services.PresenceService;
import com.vellum.workbench.ui.services.SpeculationService;
import com.vellum.workbench.ui.services.SyncEngineService;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.DecorationOverlayIcon;
import org.eclipse.jface.viewers.IDecoration;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Labels and shared icons for the Model Explorer (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7):
 * projects show their name and lifecycle state, plus a {@linkplain ProjectSyncStatus sync-status badge}
 * (ADR&nbsp;0006, Phase&nbsp;2) — <em>Modified</em>, <em>Offline</em>, <em>Syncing…</em>, <em>Conflict</em> — derived
 * from the project's pending changes and the workspace-wide {@link ConnectivityMonitor}; a synced project (the quiet
 * default) and a purely local project carry no badge. Folders and models show their reserved-structure name.
 *
 * <p><b>Dirty cue.</b> A project with uncommitted changes — local or shared — is marked as dirty: a {@code ">"} prefix
 * on its label and a small overlay badge on its icon, the conventional "has unsaved/uncommitted work" affordance. This
 * is orthogonal to the sync badge (which only shared projects carry): a modified local project shows the dirty marker
 * but no sync status.
 */
public final class WorkspaceLabelProvider extends LabelProvider {

    // The dirty overlay is the same composed image for every dirty project (a shared folder icon + one overlay), so
    // it is built once and disposed with the provider; the shared base images are platform-owned and never disposed.
    private Image dirtyFolder;

    @Override
    public String getText(Object element) {
        if (element instanceof ProjectSpaceView project) {
            String marker = project.hasUncommittedChanges() ? "> " : ""; // conventional dirty prefix (local or shared)
            String base = marker + project.localName() + " [" + project.state() + "]";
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
            // Speculative previews (§10.6): who is mid-edit, and whether their in-flight change collides with
            // this user's pending edits. Deliberately coarser than the per-element row below -- the project row says
            // that something is forming and whether it is going to be a problem, not what each operation is.
            java.util.List<String> editing = SpeculationService.get().speculatingIn(project.projectId());
            if (!editing.isEmpty()) {
                label += "  · editing: " + String.join(", ", editing);
                if (SpeculationService.get().collidesIn(project.projectId())) {
                    label += " (collides)";
                }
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
                // The display §10.6 asks for, in the form a tree editor can give it: not a rendered foreign model
                // state, but who is changing this element, what they are changing, and whether it collides. null
                // (not "") when no peer's edit reaches this row, so an undecorated row is not silently widened.
                String speculation =
                        SpeculationService.get().summaryFor(entry.project().projectId(), entry.node().id());
                if (speculation != null) {
                    name += "  · " + speculation;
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
        if (element instanceof ProjectSpaceView project) {
            Image folder = images.getImage(ISharedImages.IMG_OBJ_FOLDER);
            return project.hasUncommittedChanges() ? dirtyFolderIcon(folder) : folder;
        }
        if (element instanceof StructuredEntry entry) {
            String key = entry.node().kind() == NodeKind.FOLDER
                    ? ISharedImages.IMG_OBJ_FOLDER
                    : ISharedImages.IMG_OBJ_ELEMENT;
            return images.getImage(key);
        }
        return null;
    }

    /** The folder icon with the dirty overlay in its bottom-right corner; composed once and cached, else the plain base. */
    private Image dirtyFolderIcon(Image base) {
        if (dirtyFolder == null) {
            ImageDescriptor overlay =
                    AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", "icons/dirty_ovr.svg");
            if (overlay == null) {
                return base; // overlay icon missing — fall back to the plain folder (the ">" prefix still marks it)
            }
            dirtyFolder = new DecorationOverlayIcon(base, overlay, IDecoration.BOTTOM_RIGHT).createImage();
        }
        return dirtyFolder;
    }

    @Override
    public void dispose() {
        if (dirtyFolder != null) {
            dirtyFolder.dispose();
            dirtyFolder = null;
        }
        super.dispose();
    }
}
