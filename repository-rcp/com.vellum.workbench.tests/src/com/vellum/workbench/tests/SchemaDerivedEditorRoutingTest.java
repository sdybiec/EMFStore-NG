package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.vellum.workbench.emf.ModelEditorOpener;

import java.util.List;
import java.util.Optional;

import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.junit.Test;

/**
 * Editor routing by <b>schema</b> content-type (ADR 0014 phase 6), against the running platform's real content-type
 * registry — the one place the two "content types" in this tree meet, and the one place a test can show they meet in
 * only the permitted direction.
 *
 * <p>Two claims, and the second is the one that had to be true before any of this could ship:
 *
 * <ol>
 *   <li>A family's own offer comes <b>first</b>, ahead of everything the platform's content probe found.</li>
 *   <li><b>EMF is untouched.</b> Its handler contributes no ids — the synthetic-XMI probe already routes an EMF model
 *       correctly — so the list the opener builds for an EMF model is byte-for-byte the list it built before this
 *       existed. That is asserted here against the live registry rather than argued, because "the EMF path is
 *       unchanged" is the claim every phase of ADR 0014 has had to make and the one a unit test over a fake registry
 *       cannot make.</li>
 * </ol>
 */
public class SchemaDerivedEditorRoutingTest {

    private static final String SCHEME = "demo";
    private static final String OFFERED = "com.example.demo.contentType";

    /** The probe's own answer for a real generated metamodel — the baseline every claim below is relative to. */
    @Test
    public void theProbeFindsAContentTypeForAGeneratedMetamodel() {
        List<String> probed = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI, null);
        assertFalse("the platform's content probe matched nothing for the ExtendedLibrary namespace, so every "
                + "comparison in this class would be against an empty list and prove nothing", probed.isEmpty());
    }

    @Test
    public void anEmfModelsRoutingIsUnchangedByTheSchemaAxis() {
        List<String> probed = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI, null);
        List<String> withSchema = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI,
                ContentType.of(ContentType.SCHEME_EMF, EXTLibraryPackage.eNS_URI));

        assertEquals("the EMF family offers no editor ids, so passing its schema content-type must change nothing",
                probed, withSchema);
    }

    @Test
    public void aFamilysOfferComesAheadOfWhatTheProbeFound() {
        List<String> probed = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI, null);
        ContentTypes.bind(offering(OFFERED));
        try {
            List<String> routed = ModelEditorOpener.editorContentTypeIds(
                    EXTLibraryPackage.eNS_URI, ContentType.of(SCHEME, "acme/order"));

            assertEquals("the family's offer is the most specific id and must be tried first",
                    OFFERED, routed.get(0));
            assertEquals("everything the probe found must still follow it, in order",
                    probed, routed.subList(1, routed.size()));
        } finally {
            ContentTypes.unbind(SCHEME);
        }
    }

    /** An unbound family, or one with nothing to say, leaves the list exactly as the probe built it. */
    @Test
    public void anUnboundFamilyChangesNothing() {
        List<String> probed = ModelEditorOpener.editorContentTypeIds(EXTLibraryPackage.eNS_URI, null);
        List<String> routed = ModelEditorOpener.editorContentTypeIds(
                EXTLibraryPackage.eNS_URI, ContentType.of("never-bound", "acme/order"));
        assertEquals(probed, routed);
        assertTrue("sanity: nothing in this test leaked a binding", ContentTypes.handlerFor(
                ContentType.of("never-bound", "acme/order")).isEmpty());
    }

    private static ContentTypeHandler offering(String editorContentTypeId) {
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
                return List.of(editorContentTypeId);
            }
        };
    }
}
