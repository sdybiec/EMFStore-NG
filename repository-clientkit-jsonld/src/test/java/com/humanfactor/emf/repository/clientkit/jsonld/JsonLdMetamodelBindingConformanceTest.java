package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;
import com.humanfactor.emf.repository.clientkit.testkit.MetamodelBindingContract;

import java.util.List;

/**
 * The JSON-LD family satisfies the shared {@link MetamodelBindingContract}.
 *
 * <p>It is the family that exercises the contract's "empty is legitimate" branches: a {@code @context} needs no
 * distributed blob, so {@code metamodelArtifact()} is empty and discovery must succeed from the bare id instead.
 */
class JsonLdMetamodelBindingConformanceTest extends MetamodelBindingContract<JsonLdDocument> {

    private static final String CTX = "https://example.org/context/conformance.jsonld";

    private final JsonLdMetamodelBinding binding = new JsonLdMetamodelBinding(CTX);

    @Override
    protected MetamodelBinding<JsonLdDocument> binding() {
        return binding;
    }

    @Override
    protected JsonLdDocument model() {
        return new JsonLdDocument(CTX, List.of());
    }

    @Override
    protected MetamodelBindingProvider provider() {
        return new JsonLdMetamodelBindingProvider();
    }
}
