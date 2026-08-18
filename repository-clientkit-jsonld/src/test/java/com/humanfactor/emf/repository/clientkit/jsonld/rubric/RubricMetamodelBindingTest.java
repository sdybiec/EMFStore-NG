package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelArtifact;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;

import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The rubric-json MetamodelBinding + its self-registered provider, resolved from a distributed artifact. */
class RubricMetamodelBindingTest {

    private static final String MM_ID = "https://example.org/metamodels/lib/1";
    private static final byte[] RUBRIC = ("""
            { "$grammar": "vellum/rubric/1", "id": "%s",
              "classes": {
                "Library": { "features": {
                  "books": { "ref": "Book", "containment": true, "many": true, "conflict": "keyed:isbn" } } },
                "Book": { "features": { "isbn": { "attr": "string" } } } } }""".formatted(MM_ID)).getBytes(UTF_8);

    private static MetamodelArtifact artifact() {
        return new MetamodelArtifact(MM_ID, MetamodelArtifact.RUBRIC_JSON, RUBRIC);
    }

    @Test
    void bindsaRubricArtifactWithaSchemaDerivedConflictPolicyAndaDistributableArtifact() {
        MetamodelBinding<?> binding = new RubricMetamodelBindingProvider().bind(artifact()).orElseThrow();

        assertEquals(MM_ID, binding.metamodelId());
        assertEquals(MM_ID, binding.mapper().metamodelId());
        assertEquals(ChangeFidelity.SNAPSHOT_DIFF, binding.changeFidelity());
        assertTrue(binding.liveRecorder(null).isEmpty());

        // the conflict policy is derived from the Rubric's declaration, not from the document.
        @SuppressWarnings("unchecked")
        MetamodelBinding<JsonLdDocument> typed = (MetamodelBinding<JsonLdDocument>) binding;
        FeatureConflictPolicy policy = typed.conflictPolicy(null).orElseThrow();
        assertEquals(Optional.of("isbn"), policy.uniqueKey("books"));

        // the metamodel is a distributable artifact — its rubric-json bytes round-trip.
        MetamodelArtifact out = binding.metamodelArtifact().orElseThrow();
        assertEquals(MetamodelArtifact.RUBRIC_JSON, out.format());
        assertEquals(MM_ID, out.metamodelId());
        assertArrayEquals(RUBRIC, out.bytes());
    }

    @Test
    void ignoresOtherFormatsAndaBareId() {
        RubricMetamodelBindingProvider provider = new RubricMetamodelBindingProvider();
        assertTrue(provider.bind(new MetamodelArtifact("x", "ecore", new byte[0])).isEmpty(), "another format");
        assertTrue(provider.bind(MM_ID).isEmpty(), "a Rubric cannot be rebuilt from a bare id — it needs its bytes");
    }

    @Test
    void isDiscoveredByServiceLoaderThroughMetamodelBindings() {
        MetamodelBinding<?> discovered = MetamodelBindings.serviceLoaded().forMetamodel(artifact()).orElseThrow();
        assertInstanceOf(RubricMetamodelBinding.class, discovered);
        assertEquals(MM_ID, discovered.metamodelId());
    }
}
