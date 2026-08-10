package com.humanfactor.emf.repository.it.emf;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Validates the file-based EMF loading path the performance benchmark relies on: load the Extended
 * Library metamodel from {@code models/library.ecore}, generate a {@link GutenbergModel} instance, save
 * it to disk, reload it via {@link EmfModelMapper#loadXmi(ResourceSet, URI, Path)} (the streamed
 * file overload), and map it into a Vellum {@link Project}. Proves the ecore-factory registration and
 * the {@code Path} overload work end to end against real files.
 */
class GutenbergModelTest {

    @Test
    void loadsTheEcoreMetamodelAndRoundTripsAGeneratedInstanceThroughFiles(@TempDir Path dir) throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();

        // 1) Load the metamodel from the real .ecore file.
        ResourceSet metaSet = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(metaSet, ecoreUri).get(0);
        assertEquals("extlibrary", pkg.getName());
        assertNotNull(pkg.getEClassifier("Book"));

        // 2) Generate an instance and save it to a file.
        Path xmi = dir.resolve("gutenberg.xmi");
        XMIResource generated = GutenbergModel.generate(pkg, metaSet,
                URI.createFileURI(xmi.toAbsolutePath().toString()), 100);
        generated.save(Map.of());

        // 3) Reload from the file via the streamed Path overload, in a fresh set, and map to a Project.
        ResourceSet loadSet = mapper.newResourceSet(pkg);
        XMIResource loaded = mapper.loadXmi(loadSet, URI.createFileURI("gutenberg.xmi"), xmi);
        Project project = mapper.toProject(loaded);

        // 100 books + 5 writers + 10 borrowers + 1 library = 116 elements.
        int elements = 0;
        for (ModelElementId ignored : project.elementIds()) {
            elements++;
        }
        assertEquals(116, elements);
        // A book carries its title/author reference through the mapping.
        ModelElementId bookId = ModelElementId.fromString("b0");
        ModelElement book = project.element(bookId);
        assertNotNull(book, "book b0 should map by its XMI id");
        assertEquals("Book 0", book.getAttribute("title"));
        assertEquals(1, book.references("author").size());
    }

    @Test
    void loadsTheCheckedInGutenbergXmiFixtureFromDisk() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        mapper.loadMetamodel(rs, ecoreUri);

        Path gutenberg = Path.of(getClass().getResource("/models/gutenberg.xmi").toURI());
        XMIResource loaded = mapper.loadXmi(rs, URI.createFileURI("gutenberg.xmi"), gutenberg);
        Project project = mapper.toProject(loaded);

        int elements = 0;
        for (ModelElementId ignored : project.elementIds()) {
            elements++;
        }
        assertEquals(576, elements); // 500 books + 25 writers + 50 borrowers + 1 library
        assertEquals("Project Gutenberg",
                project.element(ModelElementId.fromString("library")).getAttribute("name"));
    }
}
