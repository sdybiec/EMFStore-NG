package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Scheme-keyed dispatch for the {@link ContentTypes} registry (ADR 0014, phase 1). */
class ContentTypesTest {

    private static final String NS = "http://example.org/library/1.0";

    @AfterEach
    void cleanup() {
        ContentTypes.unbind("cambium");
        ContentTypes.unbind("emf");
    }

    @Test
    void handlerForReturnsTheBoundHandlerByScheme() {
        ContentTypeHandler cambium = new NoBackingHandler("cambium");
        ContentTypes.bind(cambium);
        assertSame(cambium, ContentTypes.handlerFor(ContentType.of("cambium", NS)).orElseThrow());
    }

    @Test
    void unknownSchemeYieldsEmpty() {
        assertTrue(ContentTypes.handlerFor(ContentType.of("rubric", "acme/order")).isEmpty(),
                "no handler bound for scheme ⇒ empty (the modelled 'nothing to do' case)");
    }

    @Test
    void bindReplacesByScheme() {
        ContentTypeHandler first = new NoBackingHandler("emf");
        ContentTypeHandler second = new NoBackingHandler("emf");
        ContentTypes.bind(first);
        ContentTypes.bind(second);
        assertSame(second, ContentTypes.handlerFor(ContentType.of("emf", NS)).orElseThrow());
    }

    @Test
    void unbindRemoves() {
        ContentTypes.bind(new NoBackingHandler("cambium"));
        ContentTypes.unbind("cambium");
        assertTrue(ContentTypes.handlerFor(ContentType.of("cambium", NS)).isEmpty());
    }

    /** A family with no downloadable schema — the shape that replaces "seam unbound → skip". */
    private record NoBackingHandler(String scheme) implements ContentTypeHandler {
        @Override
        public boolean isResolvable(ContentType contentType) {
            return true;
        }

        @Override
        public Optional<byte[]> backingArtifact(ContentType contentType) {
            return Optional.empty();
        }

        @Override
        public String distributionKey(ContentType contentType) {
            return contentType.identifier();
        }

        @Override
        public void register(ContentType contentType, byte[] artifact) {
            // no-op: nothing to distribute, nothing to register
        }
    }

    @Test
    void noBackingHandlerModelsTheEmfFreeCase() {
        ContentTypeHandler h = new NoBackingHandler("emf");
        ContentType ct = ContentType.of("emf", NS);
        assertTrue(h.isResolvable(ct));
        assertTrue(h.backingArtifact(ct).isEmpty());
        assertEquals(NS, h.distributionKey(ct));
    }
}
