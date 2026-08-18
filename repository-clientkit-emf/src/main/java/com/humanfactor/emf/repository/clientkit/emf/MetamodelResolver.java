package com.humanfactor.emf.repository.clientkit.emf;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;

/**
 * Resolves a model's metamodel {@link EPackage} from its namespace URI (ADR 0008; ADR 0011 phase 4) — the EMF SDK
 * layer's metamodel-lookup seam, promoted out of the RCP so a headless EMF consumer can materialize a versioned
 * {@code Project} back into an EMF model ({@link EmfModelMapper#toResource}) without depending on <em>how</em>
 * metamodels are registered. A host binds an implementation over its registry (the workbench binds one over EMF's
 * global package registry plus its dynamic {@code .ecore} store); a plain resolver over {@link MetamodelRegistry} or
 * EMF's global {@link EPackage.Registry} serves a non-UI embedder.
 */
public interface MetamodelResolver {

    /** The metamodel registered under {@code nsUri}, or empty if none is known. */
    Optional<EPackage> resolve(String nsUri);
}
