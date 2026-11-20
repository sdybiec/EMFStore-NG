package com.vellum.rcp.ui.changetree;

import org.eclipse.jface.resource.ImageDescriptor;

/**
 * The registry the change tree consults for per-type element icons (drill-down
 * {@code vellum-rcp-commit-update-dialogs.md} §2). The EMF integration bundle {@linkplain #set installs} an
 * {@link ElementIcons} at start-up; until then (or when it declines a type) {@link #iconFor} returns {@code null} and
 * the tree paints its generic element icon. Kept in this EMF-free bundle so the change dialogs never depend on EMF.
 */
public final class ElementTypeIcons {

    private static volatile ElementIcons provider;

    private ElementTypeIcons() {
    }

    /** Install the element-icon provider (the EMF bundle does this at workbench start-up). */
    public static void set(ElementIcons elementIcons) {
        provider = elementIcons;
    }

    /** The icon for an element's own {@code image} (see {@link ElementIcons#imageFor}), or {@code null} (best-effort). */
    public static ImageDescriptor imageFor(Object image) {
        ElementIcons current = provider;
        if (current == null || image == null) {
            return null;
        }
        try {
            return current.imageFor(image);
        } catch (RuntimeException failed) {
            return null; // an image lookup must never break the tree
        }
    }

    /** The icon for {@code type}, or {@code null} when no provider is installed or it has none (best-effort). */
    public static ImageDescriptor iconFor(String type) {
        ElementIcons current = provider;
        if (current == null || type == null) {
            return null;
        }
        try {
            return current.iconFor(type);
        } catch (RuntimeException failed) {
            return null; // a metamodel-icon lookup must never break the tree
        }
    }
}
