package com.vellum.workbench.ui.actions;

import java.util.Optional;
import java.util.Set;

/**
 * A layer seam for per-project metamodel distribution (Option B(i); drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.8). The share and checkout flows live in this UI bundle, but
 * producing/registering {@code .ecore} content needs the workbench metamodel registry, which lives in the EMF layer
 * ({@code com.vellum.workbench.emf}) — and that bundle depends on this one, not the reverse. So the EMF layer
 * <b>binds</b> an {@link Access} implementation at start-up and the flows call through it when present; when it is
 * absent (headless, or the EMF layer inactive) B(i) is simply skipped and share/checkout behave exactly as before.
 *
 * <p>The same inversion the change-tree icons use ({@code ElementTypeIcons}).
 */
public final class MetamodelDistribution {

    /** The EMF-layer capability the share/checkout flows call through. */
    public interface Access {
        /** Whether the workbench can already resolve {@code nsUri} (so nothing needs fetching). */
        boolean isRegistered(String nsUri);

        /** The {@code .ecore} bytes to upload for {@code nsUri}, or {@code null} when the workbench cannot produce them. */
        byte[] ecoreFor(String nsUri);

        /** Registers downloaded {@code .ecore} bytes into the workbench (and persists them); returns the nsURIs added. */
        Set<String> register(byte[] ecore);
    }

    private static volatile Access access;

    private MetamodelDistribution() {
    }

    /** Binds the EMF-layer implementation (called once from the EMF start-up). */
    public static void bind(Access impl) {
        access = impl;
    }

    /** The bound implementation, or empty when the EMF layer is not active (headless / not installed). */
    public static Optional<Access> access() {
        return Optional.ofNullable(access);
    }
}
