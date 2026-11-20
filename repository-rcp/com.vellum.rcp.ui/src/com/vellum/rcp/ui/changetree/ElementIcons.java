package com.vellum.rcp.ui.changetree;

import org.eclipse.jface.resource.ImageDescriptor;

/**
 * Supplies a metamodel icon for a model-element type (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2). A
 * seam so this EMF-free UI bundle can show a type's real icon in the change tree without depending on EMF: the EMF
 * integration bundle contributes an implementation (via {@link ElementTypeIcons#set}) that resolves the type through
 * the EMF.Edit item providers. {@code null} means "no icon for this type" — the tree then falls back to a generic
 * element icon.
 */
@FunctionalInterface
public interface ElementIcons {

    /** An icon for a model element of metamodel {@code type}, or {@code null} if none is available. */
    ImageDescriptor iconFor(String type);

    /**
     * An icon for one element's own {@code image}, as the resolver's {@code NameResolver.imageOf} gave it, or
     * {@code null}. For EMF that is what an item provider's {@code getImage} returned, a URL or a composed image,
     * which only the EMF bundle can turn into pixels; this bundle passes it through without knowing what it is.
     */
    default ImageDescriptor imageFor(Object image) {
        return null;
    }
}
