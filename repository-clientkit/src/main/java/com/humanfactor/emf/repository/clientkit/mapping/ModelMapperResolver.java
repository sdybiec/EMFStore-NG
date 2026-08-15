package com.humanfactor.emf.repository.clientkit.mapping;

import java.util.Optional;

/**
 * Resolves a {@link ModelMapper} from a metamodel identifier (ADR 0008) — the framework-neutral "decoder ring" lookup
 * the checkout/open path uses. Given the id Vellum persisted with a project ({@link ModelMapper#metamodelId()}), it
 * returns the mapper that materializes that metamodel, or empty when none is registered (the caller then reports a
 * missing metamodel, or falls back to prompting).
 *
 * <p>The wildcard on the returned mapper keeps the resolver framework-neutral: the neutral kit resolves and hands the
 * mapper to the framework-specific layer, which knows the concrete {@code M}. This is the seam the workbench's
 * EMF {@code MetamodelResolver} / metamodel registry becomes one implementation of.
 */
public interface ModelMapperResolver {

    /** The mapper registered under {@code metamodelId}, or empty if none is known. */
    Optional<ModelMapper<?>> resolve(String metamodelId);
}
