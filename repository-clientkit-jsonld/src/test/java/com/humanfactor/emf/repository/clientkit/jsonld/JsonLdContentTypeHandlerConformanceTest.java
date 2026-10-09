package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.testkit.ContentTypeHandlerContract;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * The JSON family's handler under the neutral {@link ContentTypeHandlerContract} (ADR 0014 phase 6) — the run that
 * makes the contract's laws mean something, because this family answers differently from EMF on nearly all of them:
 * resolvable unconditionally, a grammar rather than an {@code .ecore} to distribute, and an editor content type it
 * routes by identity because nothing can probe its bytes.
 *
 * <p>{@link #withBackingArtifact()} is the Rubric the handler starts out holding, so the publish &rarr; fetch &rarr;
 * register round trip runs against a real {@code rubric-json} payload; a plain {@code @context} has none, which is the
 * "no-backing family" case ADR 0014 modelled and {@link JsonLdContentTypeHandlerTest} pins separately.
 */
class JsonLdContentTypeHandlerConformanceTest extends ContentTypeHandlerContract {

    static final String RUBRIC_ID = "https://example.org/metamodels/orders/1.0";

    static final String RUBRIC_JSON = """
            {
              "$grammar": "vellum/rubric/1",
              "id": "https://example.org/metamodels/orders/1.0",
              "name": "orders",
              "classes": {
                "Order": {
                  "features": {
                    "reference": { "attr": "string", "required": true },
                    "lines":     { "ref": "Line", "containment": true, "many": true } } },
                "Line": { "features": { "sku": { "attr": "string" } } }
              }
            }""";

    private final JsonLdContentTypeHandler handler = new JsonLdContentTypeHandler(
            Map.of(RUBRIC_ID, RUBRIC_JSON.getBytes(StandardCharsets.UTF_8)), bytes -> { });

    @Override
    protected ContentTypeHandler handler() {
        return handler;
    }

    @Override
    protected ContentType ownContentType() {
        return ContentType.of(ContentType.SCHEME_JSONLD, RUBRIC_ID);
    }

    @Override
    protected Optional<ContentType> withBackingArtifact() {
        return Optional.of(ownContentType());
    }
}
