package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;

import java.util.Optional;
import org.eclipse.emf.ecore.EPackage;

/**
 * The EMF {@link MetamodelBindingProvider} (ADR 0011), self-registered via {@code META-INF/services} so a consumer with
 * {@code repository-clientkit-emf} on its classpath resolves EMF metamodels automatically. It binds from a distributed
 * {@code .ecore} {@link MetamodelArtifact}: parses the bytes to {@link EPackage}s and returns the binding for the one
 * whose nsURI matches the artifact's id. A bare metamodel id is not enough (EMF needs the schema), so {@link #bind
 * (String)} stays empty.
 */
public final class EmfMetamodelBindingProvider implements MetamodelBindingProvider {

    @Override
    public String framework() {
        return "emf";
    }

    @Override
    public java.util.List<String> formats() {
        return java.util.List.of(MetamodelArtifact.ECORE);
    }

    @Override
    public Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
        if (!MetamodelArtifact.ECORE.equals(metamodel.format())) {
            return Optional.empty(); // not an Ecore serialization — some other framework's format
        }
        for (EPackage metamodelPackage : EmfMetamodels.fromEcore(metamodel.bytes())) {
            if (metamodel.metamodelId().equals(metamodelPackage.getNsURI())) {
                return Optional.of(new EmfMetamodelBinding(metamodelPackage));
            }
        }
        return Optional.empty(); // the bundle carried no package under the requested id
    }
}
