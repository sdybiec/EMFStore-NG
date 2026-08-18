package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ChangeFidelity;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindings;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The JSON-LD reference {@link MetamodelBinding} (ADR 0011): it reports the {@code @context} id, offers snapshot-diff
 * change capture (no live recorder) and a conflict policy derived from the document, needs no distributed metamodel
 * blob, and is discovered from the bare context id via the {@code ServiceLoader}-registered
 * {@link JsonLdMetamodelBindingProvider}.
 */
class JsonLdMetamodelBindingTest {

    private static final String CTX = "https://example.org/context.jsonld";

    @Test
    void bundlesTheCollaborators() {
        JsonLdMetamodelBinding binding = new JsonLdMetamodelBinding(CTX);

        assertEquals(CTX, binding.metamodelId());
        assertEquals(CTX, binding.mapper().metamodelId());
        assertEquals(ChangeFidelity.SNAPSHOT_DIFF, binding.changeFidelity());

        JsonLdDocument document = new JsonLdDocument(CTX, List.of());
        assertTrue(binding.liveRecorder(document).isEmpty(), "snapshot-diff fidelity: no live recorder");
        assertTrue(binding.conflictPolicy(document).isPresent(), "JSON-LD derives a conflict policy from the document");
        assertTrue(binding.metamodelArtifact().isEmpty(), "a @context needs no distributed blob");
    }

    @Test
    void providerBindsFromTheBareContextId() {
        assertEquals(CTX, new JsonLdMetamodelBindingProvider().bind(CTX).orElseThrow().metamodelId());
        assertTrue(new JsonLdMetamodelBindingProvider().bind("").isEmpty());
    }

    @Test
    void discoveredViaServiceLoader() {
        MetamodelBindings registry = MetamodelBindings.serviceLoaded();
        assertTrue(registry.frameworks().contains("jsonld"), "the JSON-LD provider is registered via META-INF/services");
        MetamodelBinding<?> resolved = registry.forId(CTX).orElseThrow();
        assertEquals(CTX, resolved.metamodelId());
    }
}
