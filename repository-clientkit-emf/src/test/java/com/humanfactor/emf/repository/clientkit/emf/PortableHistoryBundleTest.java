package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;

/**
 * A history export bundled with its metamodel (B(iii)): a portable bundle carries both the opaque server history and
 * the project's {@code .ecore}, so a client that <b>does not have the metamodel</b> gains it on import and can resolve
 * the project's types — the self-contained-export property EMFStore's Register EPackage otherwise provides.
 */
class PortableHistoryBundleTest {

    private static final String NS_URI = "http://vellum.test/lib/1.0";

    @Test
    void aBundledMetamodelRegistersOnAClientThatLackedIt() {
        EPackage metamodel = dynamicLibraryMetamodel();
        byte[] history = "opaque-server-history-bytes".getBytes(StandardCharsets.UTF_8);

        // Pack the history with its metamodel's .ecore; the result is a portable bundle carrying both.
        Map<String, byte[]> ecore = EmfMetamodels.toEcore(metamodel);
        assertTrue(ecore.containsKey(NS_URI), "the bundle carries the project's metamodel");
        assertFalse(ecore.containsKey(EcorePackage.eNS_URI), "the ubiquitous Ecore metamodel is never bundled");
        byte[] portable = PortableHistoryBundle.pack(history, ecore);
        assertTrue(PortableHistoryBundle.isPortable(portable), "the result is recognized as a portable bundle");

        // Unpack: the server history survives byte-for-byte, and the metamodel travels with it.
        PortableHistoryBundle.Contents contents = PortableHistoryBundle.unpack(portable);
        assertArrayEquals(history, contents.history(), "the server history is preserved");
        assertTrue(contents.metamodels().containsKey(NS_URI), "the metamodel is present in the unpacked bundle");

        // A fresh client cannot resolve the metamodel — until it registers what the bundle carried.
        MetamodelRegistry fresh = new MetamodelRegistry();
        assertFalse(fresh.isRegistered(NS_URI), "a fresh client does not have the metamodel");
        Set<String> registered = EmfMetamodels.registerInto(fresh, contents.metamodels());
        assertTrue(registered.contains(NS_URI), "the bundled metamodel is newly registered");

        // Now it resolves, and the loaded metamodel has the expected shape (Book.title).
        Optional<EPackage> resolved = fresh.resolve(NS_URI);
        assertTrue(resolved.isPresent(), "the client can now resolve the project's metamodel");
        EClass book = (EClass) resolved.get().getEClassifier("Book");
        assertTrue(book != null && book.getEStructuralFeature("title") != null,
                "the reconstructed metamodel keeps its structure");
    }

    @Test
    void aClientKeepsItsOwnMetamodelRatherThanTheBundledCopy() {
        EPackage metamodel = dynamicLibraryMetamodel();
        Map<String, byte[]> ecore = EmfMetamodels.toEcore(metamodel);

        MetamodelRegistry already = new MetamodelRegistry().register(metamodel);
        Set<String> registered = EmfMetamodels.registerInto(already, ecore);
        assertFalse(registered.contains(NS_URI), "a metamodel the client already has is not overwritten by the bundle");
        assertTrue(already.resolve(NS_URI).map(p -> p == metamodel).orElse(false),
                "the client's own metamodel instance is retained");
    }

    private static EPackage dynamicLibraryMetamodel() {
        EcoreFactory factory = EcoreFactory.eINSTANCE;
        EPackage pkg = factory.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI(NS_URI);
        EClass book = factory.createEClass();
        book.setName("Book");
        pkg.getEClassifiers().add(book);
        EAttribute title = factory.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        return pkg;
    }
}
