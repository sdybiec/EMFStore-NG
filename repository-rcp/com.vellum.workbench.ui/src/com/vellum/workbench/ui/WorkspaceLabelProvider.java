package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.ProjectNode;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.ISharedImages;
import org.eclipse.ui.PlatformUI;

/**
 * Labels and shared icons for the Model Explorer (drill-down {@code vellum-rcp-scaffolding-and-shell.md} §7):
 * projects show their name and lifecycle state (plus a dirty marker when there are uncommitted changes); folders
 * and models show their reserved-structure name.
 */
public final class WorkspaceLabelProvider extends LabelProvider {

    @Override
    public String getText(Object element) {
        if (element instanceof ProjectNode project) {
            String marker = project.hasUncommittedChanges() ? " *" : "";
            return project.localName() + " [" + project.state() + "]" + marker;
        }
        if (element instanceof StructuredEntry entry) {
            return entry.node().name();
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
