package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;

import java.util.Optional;

/**
 * The JSON-LD {@link MetamodelBindingProvider} (ADR 0011), self-registered via {@code META-INF/services}. A JSON-LD
 * {@code @context} needs no distributed blob, so it binds from the bare metamodel id: {@link #bind(String)} returns a
 * {@link JsonLdMetamodelBinding} for any non-blank context id. (It does not handle a byte {@code MetamodelArtifact} —
 * that is another framework's distribution format.)
 */
public final class JsonLdMetamodelBindingProvider implements MetamodelBindingProvider {

    @Override
    public String framework() {
        return "jsonld";
    }

    @Override
    public Optional<MetamodelBinding<?>> bind(String metamodelId) {
        if (metamodelId == null || metamodelId.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new JsonLdMetamodelBinding(metamodelId));
    }
}
