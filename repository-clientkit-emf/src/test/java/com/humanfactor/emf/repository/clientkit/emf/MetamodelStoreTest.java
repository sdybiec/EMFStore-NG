package com.humanfactor.emf.repository.clientkit.emf;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Stream;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetamodelStoreTest {

    @TempDir
    Path dir;

    @Test
    void registeredMetamodelSurvivesDeletingTheSource() throws Exception {
        Path srcDir = Files.createDirectory(dir.resolve("src"));
        Path source = writeEcore(srcDir, "single.ecore", "person", "http://example.com/single");

        MetamodelStore store = new MetamodelStore(dir.resolve("store"));
        Path copied = store.register(source);
        assertTrue(Files.isRegularFile(copied), "the .ecore was copied into the store");

        deleteRecursively(srcDir); // the original file is gone

        // A later session reloads from the copy — the registration survives.
        MetamodelRegistry registry = new MetamodelRegistry();
        Set<String> loaded = store.reload(registry);
        assertEquals(Set.of(copied.toString()), loaded);
        assertTrue(registry.isRegistered("http://example.com/single"));
    }

    @Test
    void registerCopiesReferencedSiblingsSoAMultiFileMetamodelSurvives() throws Exception {
        Path srcDir = Files.createDirectory(dir.resolve("src"));
        writeCrossReferencedEcores(srcDir); // library.ecore -> person.ecore (same dir)

        MetamodelStore store = new MetamodelStore(dir.resolve("store"));
        store.register(srcDir.resolve("library.ecore"));

        deleteRecursively(srcDir); // both originals gone

        MetamodelRegistry registry = new MetamodelRegistry();
        store.reload(registry);
        assertTrue(registry.isRegistered("http://example.com/library"));
        assertTrue(registry.isRegistered("http://example.com/person"),
                "the referenced sibling metamodel was copied too");
    }

    @Test
    void reRegisteringTheSameSourceIsIdempotent() throws Exception {
        Path source = writeEcore(dir, "m.ecore", "m", "http://example.com/m");
        MetamodelStore store = new MetamodelStore(dir.resolve("store"));
        store.register(source);
        store.register(source);
        assertEquals(1, store.paths().size());
    }

    @Test
    void absentStoreReadsAsEmpty() {
        assertTrue(new MetamodelStore(dir.resolve("empty")).paths().isEmpty());
    }

    @Test
    void registerThrowsUncheckedIOWhenTheStoreCannotBeWritten() throws Exception {
        Path source = writeEcore(dir, "m.ecore", "m", "http://example.com/m");
        Path notADirectory = Files.createFile(dir.resolve("store-is-a-file")); // the store "directory" is a file
        MetamodelStore store = new MetamodelStore(notADirectory);

        assertThrows(UncheckedIOException.class, () -> store.register(source));
        assertTrue(store.paths().isEmpty(), "a failed copy persists nothing");
    }

    @Test
    void copyFailureFallsBackToASessionOnlyRegistration() throws Exception {
        String nsUri = "http://example.com/session-only";
        Path source = writeEcore(dir, "m.ecore", "m", nsUri);
        MetamodelStore store = new MetamodelStore(Files.createFile(dir.resolve("store-is-a-file"))); // unwritable
        MetamodelRegistry registry = new MetamodelRegistry();

        // This session: RegisterMetamodelHandler tries to copy; the copy fails, so it registers the ORIGINAL instead.
        assertThrows(UncheckedIOException.class, () -> store.register(source));
        registry.load(URI.createFileURI(source.toString())); // the handler's session-only fallback

        // The metamodel is usable this session, but nothing was persisted...
        assertTrue(registry.isRegistered(nsUri), "registered for this session");
        assertTrue(store.paths().isEmpty(), "nothing persisted — the copy failed");

        // ...so a later session (a fresh registry + reload) does not get it back.
        MetamodelRegistry nextSession = new MetamodelRegistry();
        assertTrue(store.reload(nextSession).isEmpty(), "nothing to restore");
        assertFalse(nextSession.isRegistered(nsUri), "not restored next session");
    }

    // ---- helpers ----------------------------------------------------------------

    private Path writeEcore(Path into, String fileName, String pkgName, String nsUri) throws IOException {
        EPackage pkg = EcoreFactory.eINSTANCE.createEPackage();
        pkg.setName(pkgName);
        pkg.setNsPrefix(pkgName);
        pkg.setNsURI(nsUri);
        EClass thing = EcoreFactory.eINSTANCE.createEClass();
        thing.setName("Thing");
        pkg.getEClassifiers().add(thing);

        ResourceSet rs = new EmfModelMapper().newResourceSet();
        Path file = into.resolve(fileName);
        Resource resource = rs.createResource(URI.createFileURI(file.toString()));
        resource.getContents().add(pkg);
        resource.save(null);
        return file;
    }

    private void writeCrossReferencedEcores(Path into) throws IOException {
        ResourceSet rs = new EmfModelMapper().newResourceSet();

        EPackage person = EcoreFactory.eINSTANCE.createEPackage();
        person.setName("person");
        person.setNsPrefix("person");
        person.setNsURI("http://example.com/person");
        EClass personClass = EcoreFactory.eINSTANCE.createEClass();
        personClass.setName("Person");
        person.getEClassifiers().add(personClass);

        EPackage library = EcoreFactory.eINSTANCE.createEPackage();
        library.setName("library");
        library.setNsPrefix("library");
        library.setNsURI("http://example.com/library");
        EClass libraryClass = EcoreFactory.eINSTANCE.createEClass();
        libraryClass.setName("Library");
        EReference patrons = EcoreFactory.eINSTANCE.createEReference();
        patrons.setName("patrons");
        patrons.setEType(personClass); // cross-resource reference → written as a relative href
        patrons.setUpperBound(-1);
        libraryClass.getEStructuralFeatures().add(patrons);
        library.getEClassifiers().add(libraryClass);

        Resource personResource = rs.createResource(URI.createFileURI(into.resolve("person.ecore").toString()));
        personResource.getContents().add(person);
        Resource libraryResource = rs.createResource(URI.createFileURI(into.resolve("library.ecore").toString()));
        libraryResource.getContents().add(library);
        personResource.save(null);
        libraryResource.save(null);
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException failed) {
                    throw new RuntimeException(failed);
                }
            });
        }
    }
}
