package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * The Rubric {@link MetamodelBindingProvider} (ADR 0011; {@code docs/design/rubric-metamodel-grammar.md}),
 * self-registered via {@code META-INF/services}. Unlike the JSON-LD provider — whose {@code @context} is a bare id — a
 * Rubric is a <b>distributed definition</b>: this provider binds from a {@link MetamodelArtifact} whose
 * {@link MetamodelArtifact#format()} is {@link MetamodelArtifact#RUBRIC_JSON}, parsing its bytes into a {@link Rubric}
 * ({@link RubricParser}) and wrapping a {@link RubricMetamodelBinding}. It returns empty for any other format, and for a
 * bare id ({@link #bind(String)}) — a Rubric cannot be reconstructed without its bytes. So on checkout the
 * {@code ServiceLoader} fan-out routes a {@code rubric-json} artifact here and an {@code ecore} one to the EMF provider.
 */
public final class RubricMetamodelBindingProvider implements MetamodelBindingProvider {

    @Override
    public String framework() {
        return "rubric";
    }

    @Override
    public java.util.List<String> formats() {
        return java.util.List.of(MetamodelArtifact.RUBRIC_JSON);
    }

    @Override
    public Optional<MetamodelBinding<?>> bind(MetamodelArtifact metamodel) {
        if (metamodel == null || !MetamodelArtifact.RUBRIC_JSON.equals(metamodel.format())) {
            return Optional.empty();
        }
        Rubric rubric = RubricParser.parse(new String(metamodel.bytes(), StandardCharsets.UTF_8));
        return Optional.of(new RubricMetamodelBinding(rubric, metamodel.bytes()));
    }
}
