package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Optional;

/**
 * The self-registration seam for a metamodel framework's {@link MetamodelBinding}s (ADR 0011) — discovered via
 * {@link java.util.ServiceLoader} (a {@code META-INF/services/…MetamodelBindingProvider} entry per binding module), so
 * a consumer that has {@code repository-clientkit-emf} or {@code repository-clientkit-jsonld} on its classpath gets the
 * binding automatically, and one that has neither falls back to the neutral substrate.
 *
 * <p>A binding is per-metamodel (EMF needs the {@code EPackage}, JSON-LD the {@code @context} id), so a provider builds
 * a binding on demand: from a distributed {@link MetamodelArtifact} (with bytes to parse — EMF) via {@link #bind
 * (MetamodelArtifact)}, or from a bare metamodel id (no bytes — JSON-LD) via {@link #bind(String)}. A provider returns
 * empty for anything it does not handle.
 */
public interface MetamodelBindingProvider {

    /** The framework family this provider binds (e.g. {@code "emf"}, {@code "jsonld"}) — for diagnostics. */
    String framework();

    /**
     * Build a binding from a distributed metamodel definition (its {@link MetamodelArtifact#format()} names the
     * encoding). Empty when this provider does not understand that format.
     */
    default Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
        return Optional.empty();
    }

    /**
     * Build a binding from a bare metamodel id, for a framework whose metamodel needs no separate blob (a JSON-LD
     * {@code @context}). Empty when this provider needs a definition it was not given.
     */
    default Optional<MetamodelBinding<?>> bind(String metamodelId) {
        return Optional.empty();
    }
}
