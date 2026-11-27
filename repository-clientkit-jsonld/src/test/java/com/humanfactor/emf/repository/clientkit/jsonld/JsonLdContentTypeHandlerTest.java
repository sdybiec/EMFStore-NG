package com.humanfactor.emf.repository.clientkit.jsonld;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/**
 * What is specific to the JSON family's {@link JsonLdContentTypeHandler} (ADR 0014 phase 6) — the neutral laws every
 * handler shares are in {@link JsonLdContentTypeHandlerConformanceTest}.
 *
 * <p>Three things here are decisions rather than mechanics, and each is asserted because the alternative is plausible:
 * a plain {@code @context} publishes <em>nothing</em> and is still resolvable; a Rubric fetched under the wrong key is
 * <em>refused</em> rather than installed; and the editor content types this family offers are the payoff of routing by
 * schema identity, which exists because a JSON-LD document has no namespace an EMF content type declares.
 */
class JsonLdContentTypeHandlerTest {

    private static final String RUBRIC_ID = JsonLdContentTypeHandlerConformanceTest.RUBRIC_ID;
    private static final byte[] RUBRIC =
            JsonLdContentTypeHandlerConformanceTest.RUBRIC_JSON.getBytes(StandardCharsets.UTF_8);

    private static ContentType jsonld(String identifier) {
        return ContentType.of(ContentType.SCHEME_JSONLD, identifier);
    }

    /**
     * A plain {@code @context} is readable with nothing fetched and has nothing downloadable behind it — the
     * "no-backing family" ADR 0014 modelled, where "seam unbound ⇒ skip" became "nothing to distribute".
     */
    @Test
    void aPlainContextIsResolvableAndPublishesNothing() {
        JsonLdContentTypeHandler handler = new JsonLdContentTypeHandler();
        ContentType context = jsonld("https://schema.org/");

        assertTrue(handler.isResolvable(context),
                "a JSON-LD graph is read by the neutral substrate with or without a schema");
        assertEquals(Optional.empty(), handler.backingArtifact(context),
                "nothing downloadable describes a bare @context; share must publish nothing rather than fail");
        assertEquals("https://schema.org/", handler.distributionKey(context));
    }

    /** A Rubric is publishable, and a peer handed those bytes holds it afterwards — so its own share republishes it. */
    @Test
    void aHeldRubricIsPublishedAndRegistersOnAPeer() {
        JsonLdContentTypeHandler publisher =
                new JsonLdContentTypeHandler(Map.of(RUBRIC_ID, RUBRIC), bytes -> { });
        AtomicReference<byte[]> persisted = new AtomicReference<>();
        JsonLdContentTypeHandler peer = new JsonLdContentTypeHandler(Map.of(), persisted::set);

        byte[] published = publisher.backingArtifact(jsonld(RUBRIC_ID)).orElseThrow();
        assertEquals(Optional.empty(), peer.backingArtifact(jsonld(RUBRIC_ID)),
                "the peer has never seen this Rubric, so it has nothing to publish for it");

        peer.register(jsonld(RUBRIC_ID), published);

        assertEquals("orders", peer.rubric(RUBRIC_ID).orElseThrow().name());
        assertTrue(peer.backingArtifact(jsonld(RUBRIC_ID)).isPresent(),
                "a registered Rubric must be republishable, or the schema stops propagating at the second peer");
        assertEquals(RUBRIC.length, persisted.get().length, "the persistence hook receives the registered bytes");
    }

    /**
     * The one refusal. A catalog that serves one schema under another's key is a defect whose whole symptom is a
     * document bound to the wrong grammar, with nothing anywhere disagreeing — so it is raised at the single moment
     * both the key and the bytes are in hand.
     */
    @Test
    void aRubricFetchedUnderTheWrongKeyIsRefused() {
        JsonLdContentTypeHandler handler = new JsonLdContentTypeHandler();
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> handler.register(jsonld("https://example.org/metamodels/invoices/1.0"), RUBRIC));
        assertTrue(refused.getMessage().contains(RUBRIC_ID), () -> "the message must name the id the bytes actually "
                + "declare, since that is what tells a reader which half is wrong: " + refused.getMessage());
        assertEquals(Optional.empty(), handler.rubric("https://example.org/metamodels/invoices/1.0"));
    }

    /** Bytes that are not a Rubric at all are refused too: this handler's one artifact format is rubric-json. */
    @Test
    void bytesThatAreNotARubricAreRefused() {
        JsonLdContentTypeHandler handler = new JsonLdContentTypeHandler();
        assertThrows(RuntimeException.class,
                () -> handler.register(jsonld(RUBRIC_ID), "<ecore:EPackage/>".getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The editor route this follow-on exists for: a known Rubric yields a specific editor content type ahead of the
     * family-level one, and an unknown identifier yields the family one alone. Both are offers —
     * {@code ModelEditorSelector} still requires a purpose-built registered editor and falls through to the
     * reflective editor otherwise.
     */
    @Test
    void editorContentTypesAreDerivedFromTheSchemaIdentity() {
        JsonLdContentTypeHandler handler =
                new JsonLdContentTypeHandler(Map.of(RUBRIC_ID, RUBRIC), bytes -> { });

        assertEquals(List.of(JsonLdContentTypeHandler.EDITOR_CONTENT_TYPE_JSONLD),
                handler.editorContentTypeIds(jsonld("https://schema.org/")),
                "a document this process holds no Rubric for can only be offered the family-level editor");

        List<String> specific = handler.editorContentTypeIds(jsonld(RUBRIC_ID));
        assertEquals(2, specific.size(), () -> "expected a Rubric-specific id then the family fallback: " + specific);
        assertTrue(specific.get(0).startsWith(JsonLdContentTypeHandler.EDITOR_CONTENT_TYPE_RUBRIC_PREFIX),
                () -> "the most specific id must be the Rubric's own: " + specific);
        assertEquals(JsonLdContentTypeHandler.EDITOR_CONTENT_TYPE_JSONLD, specific.get(1),
                "the family-level id must stay last, so a workbench with only the generic editor still matches");
        assertFalse(specific.get(0).contains("/"), () -> "an Eclipse content-type id is a dotted token; the Rubric "
                + "id's IRI punctuation must be folded away, not carried through: " + specific.get(0));
    }

    /** The scheme is this family's and nothing else's — the same claim MetamodelBindingContract makes of the mapper. */
    @Test
    void theSchemeIsTheJsonLdFamilys() {
        assertEquals(ContentType.SCHEME_JSONLD, new JsonLdContentTypeHandler().scheme());
        assertEquals(new JsonLdModelMapping(RUBRIC_ID).contentType().scheme(),
                new JsonLdContentTypeHandler().scheme(),
                "the handler must own the scheme this family's mapper stamps, or a shared project dispatches to no "
                        + "handler at all");
    }
}
