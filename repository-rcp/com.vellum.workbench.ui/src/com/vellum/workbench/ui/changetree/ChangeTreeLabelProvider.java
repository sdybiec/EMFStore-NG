package com.vellum.workbench.ui.changetree;

import com.humanfactor.emf.repository.clientkit.sync.ElementAwareOperationRenderer;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.clientkit.sync.OperationKind;
import com.humanfactor.emf.repository.clientkit.sync.OperationKinds;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.vellum.workbench.ui.preferences.VellumPreferences;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.plugin.AbstractUIPlugin;

/**
 * Labels and icons for the change tree (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2). An operation's text
 * comes from the shared {@link ElementAwareOperationRenderer} (human sentences with element names resolved through the
 * {@link NameResolver}) and its icon from the semantic {@link OperationKinds#classify kind}; an {@link AffectedElement}
 * shows its resolved display name and — when {@link ElementTypeIcons} can supply one for the element's metamodel type
 * — the type's own icon, else a generic element icon. Icons are created lazily and disposed with the provider,
 * mirroring {@code ModelRepositoriesView}.
 */
public final class ChangeTreeLabelProvider extends LabelProvider {

    private final NameResolver names;
    private final OperationRenderer renderer;
    private final Map<String, Image> images = new HashMap<>();
    // Per metamodel-type icons from ElementTypeIcons; Optional.empty() caches "this type has no icon" so we do not
    // re-ask the provider on every row.
    private final Map<String, Optional<Image>> typeIcons = new HashMap<>();

    /** @param names resolves element ids to display names; drives both the operation sentences and the element leaves */
    public ChangeTreeLabelProvider(NameResolver names) {
        this.names = names;
        this.renderer = new ElementAwareOperationRenderer(names);
    }

    @Override
    public String getText(Object node) {
        if (node instanceof AbstractOperation op) {
            return renderer.label(op);
        }
        if (node instanceof AffectedElement element) {
            return elementLabel(element);
        }
        return String.valueOf(node);
    }

    /** The affected element's label per the {@code Change Views ▸ Label elements by} preference (name / id / both). */
    private String elementLabel(AffectedElement element) {
        String id = element.id().value();
        return switch (VellumPreferences.getChangeNameDisplay()) {
            case VellumPreferences.NAME_DISPLAY_ID -> id;
            case VellumPreferences.NAME_DISPLAY_BOTH -> names.nameOf(element.id()) + "  [" + id + "]";
            default -> names.nameOf(element.id());
        };
    }

    @Override
    public Image getImage(Object node) {
        if (node instanceof AbstractOperation op) {
            return icon(iconPath(OperationKinds.classify(op)));
        }
        if (node instanceof AffectedElement element) {
            return elementIcon(element);
        }
        return null;
    }

    /** The element's metamodel-type icon when one is available (EMF.Edit) and enabled, else the generic element icon. */
    private Image elementIcon(AffectedElement element) {
        String type = VellumPreferences.isChangeShowTypeIcons() ? names.typeOf(element.id()) : null;
        if (type != null) {
            Optional<Image> typeIcon = typeIcons.computeIfAbsent(type, t -> {
                ImageDescriptor descriptor = ElementTypeIcons.iconFor(t);
                return Optional.ofNullable(descriptor == null ? null : descriptor.createImage());
            });
            if (typeIcon.isPresent()) {
                return typeIcon.get();
            }
        }
        return icon("icons/change_element.svg");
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
        for (Optional<Image> typeIcon : typeIcons.values()) {
            typeIcon.ifPresent(Image::dispose);
        }
        typeIcons.clear();
        super.dispose();
    }
}
