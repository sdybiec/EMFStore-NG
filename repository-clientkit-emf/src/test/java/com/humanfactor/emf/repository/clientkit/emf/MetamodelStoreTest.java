package com.humanfactor.emf.repository.clientkit.emf;

import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetamodelStoreTest {

    @TempDir
    Path dir;

    @Test
    void addPersistsAcrossStoreInstances() {
        Path list = dir.resolve("registered.list");
        new MetamodelStore(list).add("/a/x.ecore");
        new MetamodelStore(list).add("/b/y.ecore");
        new MetamodelStore(list).add("/a/x.ecore"); // idempotent

        assertEquals(new LinkedHashSet<>(List.of("/a/x.ecore", "/b/y.ecore")), new MetamodelStore(list).paths());
    }

    @Test
    void reloadRegistersStoredMetamodelsAndPrunesMissing() throws Exception {
        Path ecore = writeEcore("http://example.com/persisted");
        String missing = dir.resolve("gone.ecore").toString();

        MetamodelStore store = new MetamodelStore(dir.resolve("registered.list"));
        store.add(ecore.toString());
        store.add(missing); // its file was never created

        MetamodelRegistry registry = new MetamodelRegistry();
        Set<String> loaded = store.reload(registry);

        assertTrue(registry.isRegistered("http://example.com/persisted"), "the stored metamodel is re-registered");
        assertEquals(Set.of(ecore.toString()), loaded, "the missing metamodel is dropped");
        assertFalse(store.paths().contains(missing), "and pruned from the persisted list");
    }

    @Test
    void absentListReadsAsEmpty() {
        assertTrue(new MetamodelStore(dir.resolve("none.list")).paths().isEmpty());
    }

    /** Writes a minimal one-package {@code .ecore} to the temp dir and returns its path. */
    private Path writeEcore(String nsUri) throws Exception {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName("m");
        pkg.setNsPrefix("m");
        pkg.setNsURI(nsUri);
        pkg.getEClassifiers().add(EcoreFactory.eINSTANCE.createEClass());
        pkg.getEClassifiers().get(0).setName("Thing");

        ResourceSet rs = new EmfModelMapper().newResourceSet(); // configures the .ecore resource factory
        Path file = dir.resolve("m.ecore");
        Resource resource = rs.createResource(URI.createFileURI(file.toString()));
        resource.getContents().add(pkg);
        resource.save(null);
        return file;
    }
}
