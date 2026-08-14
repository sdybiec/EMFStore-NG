package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.sync.OperationKind;
import com.humanfactor.emf.repository.clientkit.sync.OperationKinds;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Labels and icons for the change tree (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2). An operation's text
 * comes from the shared {@link OperationRenderer} (Phase&nbsp;1: the metamodel-agnostic basic renderer) and its icon
 * from the semantic {@link OperationKinds#classify kind}; an {@link AffectedElement} shows the model-element icon and,
 * for now, its id (the element-aware renderer resolves the display name in Phase&nbsp;2). Icons are created lazily and
 * disposed with the provider, mirroring {@code ModelRepositoriesView}.
 */
final class ChangeTreeLabelProvider extends LabelProvider {

    private final OperationRenderer renderer = OperationRenderer.basic();
    private final Map<String, Image> images = new HashMap<>();

    @Override
    public String getText(Object node) {
        if (node instanceof AbstractOperation op) {
            return renderer.label(op);
        }
        if (node instanceof AffectedElement element) {
            return element.id().value();
        }
        return String.valueOf(node);
    }

    @Override
    public Image getImage(Object node) {
        if (node instanceof AbstractOperation op) {
            return icon(iconPath(OperationKinds.classify(op)));
        }
        if (node instanceof AffectedElement) {
            return icon("icons/change_element.svg");
        }
        return null;
    }

    private static String iconPath(OperationKind kind) {
        return switch (kind) {
            case CREATE -> "icons/change_create.svg";
            case DELETE -> "icons/change_delete.svg";
            case SET -> "icons/change_set.svg";
            case ADD -> "icons/change_add.svg";
            case REMOVE -> "icons/change_remove.svg";
            case MOVE -> "icons/change_move.svg";
            case COMPOSITE -> "icons/change_composite.svg";
            case OTHER -> null;
        };
    }

    /** Lazily create and cache an image for a bundle-relative icon path; {@code null} path ⇒ no icon. */
    private Image icon(String path) {
        if (path == null) {
            return null;
        }
        return images.computeIfAbsent(path, p -> {
            ImageDescriptor descriptor = AbstractUIPlugin.imageDescriptorFromPlugin("com.vellum.workbench.ui", p);
            return descriptor == null ? null : descriptor.createImage();
        });
    }

    @Override
    public void dispose() {
        for (Image image : images.values()) {
            if (image != null) {
                image.dispose();
            }
        }
        images.clear();
        super.dispose();
    }
}
