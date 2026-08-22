package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;

/**
 * The EMF {@link EmfContentTypeHandler} reproduces Option&nbsp;B(i) metamodel distribution through the
 * metamodel-neutral seam (ADR 0014, phase 2): resolve locally when known, produce the {@code .ecore} bytes to
 * distribute, and register those bytes on a peer that lacked the metamodel — the same round-trip
 * {@code MetamodelAttachmentOverHttpTest} proves over HTTP, here headless over a {@link MetamodelRegistry}.
 */
class EmfContentTypeHandlerTest {

    private static final String NS = "http://example.org/notes/1.0";

    private static EPackage noteMetamodel() {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("notes");
        pkg.setNsPrefix("n");
        pkg.setNsURI(NS);
        EClass note = EcoreFactory.eINSTANCE.createEClass();
        note.setName("Note");
        EAttribute title = EcoreFactory.eINSTANCE.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        note.getEStructuralFeatures().add(title);
        pkg.getEClassifiers().add(note);
        return pkg;
    }

    private static ContentType emf(String nsUri) {
        return ContentType.of(ContentType.SCHEME_EMF, nsUri);
    }

    /** scheme is "emf"; the distribution key is the nsURI and ignores parameters (so the catalog dedups by identity). */
    @Test
    void schemeAndDistributionKey() {
        EmfContentTypeHandler handler = new EmfContentTypeHandler(new MetamodelRegistry());
        assertEquals(ContentType.SCHEME_EMF, handler.scheme());
        assertEquals(NS, handler.distributionKey(emf(NS)));
        assertEquals(NS, handler.distributionKey(ContentType.of("emf", NS, Map.of("v", "2.43"))),
                "parameters must not change the distribution key");
    }

    /** A registered metamodel resolves and yields distributable bytes; an unknown one does neither. */
    @Test
    void resolvableProducesBytesUnknownDoesNot() {
        MetamodelRegistry registry = new MetamodelRegistry().register(noteMetamodel());
        EmfContentTypeHandler handler = new EmfContentTypeHandler(registry);

        assertTrue(handler.isResolvable(emf(NS)));
        assertTrue(handler.backingArtifact(emf(NS)).isPresent(), "a registered metamodel is distributable");

        assertFalse(handler.isResolvable(emf("http://example.org/absent/1.0")));
        assertTrue(handler.backingArtifact(emf("http://example.org/absent/1.0")).isEmpty());
    }

    /** The full B(i) hop: produce on the source, register on a peer that lacked it — after which it resolves. */
    @Test
    void produceThenRegisterOnAPeerThatLackedIt() {
        // Source workbench: has the metamodel, produces its distributable bytes.
        EmfContentTypeHandler source = new EmfContentTypeHandler(new MetamodelRegistry().register(noteMetamodel()));
        byte[] ecore = source.backingArtifact(emf(NS)).orElseThrow();

        // Peer workbench: never had it.
        MetamodelRegistry peerRegistry = new MetamodelRegistry();
        AtomicInteger persisted = new AtomicInteger();
        EmfContentTypeHandler peer = new EmfContentTypeHandler(peerRegistry, bytes -> persisted.incrementAndGet());

        assertFalse(peer.isResolvable(emf(NS)), "the peer cannot resolve it before registering");

        peer.register(emf(NS), ecore);
        assertTrue(peer.isResolvable(emf(NS)), "registering the fetched .ecore makes it resolvable");
        assertTrue(peerRegistry.isRegistered(NS));
        assertEquals(1, persisted.get(), "the persist hook fires once when a new metamodel is registered");

        // Re-registering the same bytes adds nothing and does not persist again (idempotent, dedup-friendly).
        peer.register(emf(NS), ecore);
        assertEquals(1, persisted.get(), "re-registering an already-known metamodel must not persist again");
    }
}
