package com.vellum.workbench.emf;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;

/**
 * The default {@link MetamodelResolver}: looks the metamodel up in EMF's global {@link EPackage.Registry}. A
 * generated metamodel bundle registers its {@code EPackage} under its {@code nsURI} there, so models of registered
 * metamodels open in the reflective editor with no extra configuration. A dynamic {@code .ecore} metamodel that is
 * not registered resolves to empty — the editor reports it, pending the dynamic-metamodel registry (M2).
 */
public final class RegistryMetamodelResolver implements MetamodelResolver {

    @Override
    public Optional<EPackage> resolve(String nsUri) {
        if (nsUri == null || nsUri.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(EPackage.Registry.INSTANCE.getEPackage(nsUri));
    }
}
