package com.humanfactor.emf.repository.clientkit.emf;

import java.nio.file.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The metamodel registry (M2): loading a dynamic {@code .ecore} makes its metamodel resolvable by namespace URI, a
 * programmatically-registered {@code EPackage} resolves, unknown URIs fall back to EMF's global registry, and
 * everything else resolves to empty.
 */
class MetamodelRegistryTest {

    private static final String LIBRARY_NS = "http://www.humanfactor.com/Library/2.2.0";

    private URI ecore(String name) throws Exception {
        return URI.createFileURI(Path.of(getClass().getResource("/models/" + name).toURI()).toString());
    }

    @Test
    void loadsADynamicEcoreAndResolvesItByNsUri() throws Exception {
        MetamodelRegistry registry = new MetamodelRegistry().load(ecore("library220.ecore"));

        assertTrue(registry.isRegistered(LIBRARY_NS), "the loaded metamodel is registered");
        assertEquals(LIBRARY_NS, registry.resolve(LIBRARY_NS).orElseThrow().getNsURI());
        assertTrue(registry.registeredNsUris().contains(LIBRARY_NS));
    }

    @Test
    void registersAProgrammaticPackage() {
        EPackage shop = EcoreFactory.eINSTANCE.createEPackage();
        shop.setName("shop");
        shop.setNsPrefix("shop");
        shop.setNsURI("http://example.com/shop");

        MetamodelRegistry registry = new MetamodelRegistry().register(shop);

        assertSame(shop, registry.resolve("http://example.com/shop").orElseThrow());
    }

    @Test
    void fallsBackToTheGlobalRegistry() {
        MetamodelRegistry registry = new MetamodelRegistry();

        assertSame(EcorePackage.eINSTANCE, registry.resolve(EcorePackage.eNS_URI).orElseThrow(),
                "a globally-registered metamodel resolves without being loaded");
        assertFalse(registry.registeredNsUris().contains(EcorePackage.eNS_URI),
                "the global fallback is not counted as locally registered");
    }

    @Test
    void unknownOrBlankResolvesToEmpty() {
        MetamodelRegistry registry = new MetamodelRegistry();

        assertTrue(registry.resolve("http://nope/1.0").isEmpty());
        assertTrue(registry.resolve("").isEmpty());
        assertTrue(registry.resolve(null).isEmpty());
    }
}
