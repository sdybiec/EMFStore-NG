package com.vellum.workbench.emf;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;

/**
 * Resolves a model's metamodel {@link EPackage} from its namespace URI (drill-down {@code vellum-rcp-emf-onboarding.md}
 * §2). The reflective editor needs the metamodel to materialize a versioned {@code Project} back into an EMF model
 * ({@code EmfModelMapper.toResource}); this seam is where that lookup lives, so the editor stays independent of
 * <em>how</em> metamodels are registered. The default {@link RegistryMetamodelResolver} uses EMF's global package
 * registry (generated metamodels register themselves there); a future dynamic-{@code .ecore} metamodel registry (the
 * remaining M2 scaffolding) is a drop-in replacement behind this interface.
 */
public interface MetamodelResolver {

    /** The metamodel registered under {@code nsUri}, or empty if none is known. */
    Optional<EPackage> resolve(String nsUri);
}
