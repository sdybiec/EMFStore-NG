package com.humanfactor.emf.repository.clientkit.repo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@link WorkspaceActions#editorContentTypeIds} — the schema &rarr; editor dispatch (ADR 0014 phase 6), and the three
 * ways it must come back empty rather than fail: no content-type recorded, no handler bound for the family, and a
 * family with no opinion.
 *
 * <p>All three are the ordinary case, not errors. A model shared before the stamp existed records nothing; a headless
 * consumer binds no handlers at all; and EMF deliberately contributes no ids because the content types declared for
 * its namespace already route it. The open path asks this for every model, so each must be a quiet empty list.
 */
class EditorContentTypeDispatchTest {

    private static final String SCHEME = "demo";

    @AfterEach
    void unbind() {
        ContentTypes.unbind(SCHEME);
    }

    @Test
    void aNullContentTypeOffersNothing() {
        assertTrue(WorkspaceActions.editorContentTypeIds(null).isEmpty());
    }

    @Test
    void anUnboundFamilyOffersNothing() {
        assertTrue(WorkspaceActions.editorContentTypeIds(ContentType.of(SCHEME, "acme/order")).isEmpty(),
                "a headless consumer binds no handlers; the open path must still ask and get an answer");
    }

    @Test
    void aBoundFamilysOfferIsPassedThroughInOrder() {
        ContentTypes.bind(handler(List.of("demo.specific", "demo.generic")));
        assertEquals(List.of("demo.specific", "demo.generic"),
                WorkspaceActions.editorContentTypeIds(ContentType.of(SCHEME, "acme/order")),
                "the family's order is most-specific-first and must survive the dispatch unchanged");
    }

    @Test
    void aFamilyWithNoOpinionOffersNothing() {
        ContentTypes.bind(handler(List.of()));
        assertTrue(WorkspaceActions.editorContentTypeIds(ContentType.of(SCHEME, "acme/order")).isEmpty());
    }

    private static ContentTypeHandler handler(List<String> editorIds) {
        return new ContentTypeHandler() {
            @Override public String scheme() {
                return SCHEME;
            }
            @Override public boolean isResolvable(ContentType contentType) {
                return true;
            }
            @Override public Optional<byte[]> backingArtifact(ContentType contentType) {
                return Optional.empty();
            }
            @Override public String distributionKey(ContentType contentType) {
                return contentType.identifier();
            }
            @Override public void register(ContentType contentType, byte[] artifact) {
            }
            @Override public List<String> editorContentTypeIds(ContentType contentType) {
                return editorIds;
            }
        };
    }
}
