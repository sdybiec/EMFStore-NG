package com.vellum.rcp.ui.changetree;

import com.humanfactor.emf.repository.clientkit.sync.ElementAwareOperationRenderer;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.clientkit.sync.OperationKind;
import com.humanfactor.emf.repository.clientkit.sync.OperationKinds;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.core.runtime.FileLocator;
import org.eclipse.core.runtime.Path;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.swt.graphics.Image;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.Bundle;
import java.net.URL;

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
    // Per element-image icons, keyed by the image the resolver gave (an EMF URL or composed image, both with value
    // equality), so a thousand books share one Image.
    private final Map<Object, Optional<Image>> elementImages = new HashMap<>();
    private final ChangeTreeSettings settings;

    /**
     * With {@link ChangeTreeSettings#defaults()} — names, no type icons.
     *
     * @param names resolves element ids to display names; drives both the operation sentences and the element leaves
     */
    public ChangeTreeLabelProvider(NameResolver names) {
        this(names, ChangeTreeSettings.defaults());
    }

    /**
     * @param names    resolves element ids to display names
     * @param settings the host's display choices; see {@link ChangeTreeSettings} for why this is not a preference
     */
    public ChangeTreeLabelProvider(NameResolver names, ChangeTreeSettings settings) {
        this.settings = settings;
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
        return switch (settings.nameDisplay()) {
            case ChangeTreeSettings.NAME_DISPLAY_ID -> id;
            case ChangeTreeSettings.NAME_DISPLAY_BOTH -> names.nameOf(element.id()) + "  [" + id + "]";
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

    /**
     * The element's own icon when its resolver has one (an item provider's image, which a dynamic metamodel has too),
     * else its metamodel-type icon, else the generic element icon; the first two only when type icons are enabled.
     */
    private Image elementIcon(AffectedElement element) {
        Object image = settings.showTypeIcons() ? names.imageOf(element.id()) : null;
        if (image != null) {
            Optional<Image> own = elementImages.computeIfAbsent(image, i -> {
                ImageDescriptor descriptor = ElementTypeIcons.imageFor(i);
                return Optional.ofNullable(descriptor == null ? null : descriptor.createImage());
            });
            if (own.isPresent()) {
                return own.get();
            }
        }
        String type = settings.showTypeIcons() ? names.typeOf(element.id()) : null;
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

    /**
     * Lazily create and cache an image for an icon path relative to <b>this</b> bundle; {@code null} ⇒ no icon.
     *
     * <h2>Why not {@code AbstractUIPlugin.imageDescriptorFromPlugin}</h2>
     * That is what this did, and it named {@code "com.vellum.workbench.ui"} as the bundle to load from — so a
     * widget intended to be reusable fetched its images out of the Vellum Workbench's application bundle by id.
     * The eight {@code change_*.svg} files moved here with the widget (nothing else referenced them), and this
     * now resolves them against whichever bundle this class was loaded from, which is the only answer that stays
     * true if the kit is ever repackaged.
     *
     * <p>It also keeps this bundle free of {@code org.eclipse.ui}, which is a property worth protecting rather
     * than a coincidence: an RCP host has that bundle anyway, but a kit that requires it cannot be used from an
     * SWT/JFace application that is not an Eclipse workbench, and nothing here needs it.
     */
    private Image icon(String path) {
        if (path == null) {
            return null;
        }
        return images.computeIfAbsent(path, p -> {
            Bundle bundle = FrameworkUtil.getBundle(ChangeTreeLabelProvider.class);
            URL url = bundle == null ? null : FileLocator.find(bundle, new Path(p), null);
            return url == null ? null : ImageDescriptor.createFromURL(url).createImage();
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
        for (Optional<Image> own : elementImages.values()) {
            own.ifPresent(Image::dispose);
        }
        elementImages.clear();
        super.dispose();
    }
}
