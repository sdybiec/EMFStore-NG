package com.vellum.workbench.emf;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelResolver;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;

/**
 * The default {@link MetamodelResolver}: delegates to the workbench-wide {@link WorkbenchMetamodels#registry()},
 * which resolves a namespace URI against the dynamic {@code .ecore} metamodels registered through the
 * Register-Metamodel action first, then falls back to EMF's global {@link EPackage.Registry} for generated
 * metamodels. A model whose metamodel is neither loaded nor generated resolves to empty — the editor reports it.
 */
public final class RegistryMetamodelResolver implements MetamodelResolver {

    @Override
    public Optional<EPackage> resolve(String nsUri) {
        return WorkbenchMetamodels.registry().resolve(nsUri);
    }
}
