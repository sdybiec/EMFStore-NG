package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Optional;
import java.util.Set;

/**
 * An inversion-of-control seam for per-project metamodel distribution (Option&nbsp;B(i); ADR 0008/0011 phase 4). The
 * share and checkout flows need to produce and register a metamodel's distributable bytes, but must not depend on a
 * metamodeling framework (the neutral client stays framework-agnostic). So a framework layer <b>binds</b> an
 * {@link Access} implementation and the flows call through it when present; when it is absent (headless, or no
 * framework layer active) B(i) is simply skipped and share/checkout behave exactly as before.
 *
 * <p>Promoted out of the RCP into the SDK so a non-UI consumer can bind metamodel distribution the same way. The
 * bytes are format-opaque here — the EMF binding produces {@code .ecore}; a future binding could produce another
 * format — and the richer {@link MetamodelArtifact} / {@link MetamodelBinding} path is the structured successor to
 * this raw-bytes seam.
 */
public final class MetamodelDistribution {

    /** The framework-layer capability the share/checkout flows call through. */
    public interface Access {
        /** Whether the consumer can already resolve {@code metamodelId} (so nothing needs fetching). */
        boolean isRegistered(String metamodelId);

        /** The distributable bytes for {@code metamodelId} (e.g. {@code .ecore}), or {@code null} when unavailable. */
        byte[] metamodelFor(String metamodelId);

        /** Registers downloaded metamodel bytes (and persists them); returns the metamodel ids added. */
        Set<String> register(byte[] metamodel);
    }

    private static volatile Access access;

    private MetamodelDistribution() {
    }

    /** Binds the framework-layer implementation (called once at start-up). */
    public static void bind(Access impl) {
        access = impl;
    }

    /** The bound implementation, or empty when no framework layer is active (headless / not installed). */
    public static Optional<Access> access() {
        return Optional.ofNullable(access);
    }
}
