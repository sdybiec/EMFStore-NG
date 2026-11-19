package com.humanfactor.emf.repository.clientkit.samples;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless coverage of the bundled {@link SampleLibrary}: registering the sample metamodels from the classpath (both
 * the Library and the Person metamodel it references) and mapping the {@code gutenberg.library} instance to a
 * versioned {@link Project}. The {@code provisionLocal} convenience is exercised through the RCP handler; here we
 * cover the server-free register/map halves that need no workspace store.
 */
class SampleLibraryTest {

    @Test
    void registersBothSampleMetamodels() {
        MetamodelRegistry registry = new MetamodelRegistry();

        Set<String> registered = new SampleLibrary().register(registry);

        assertTrue(registered.contains(SampleLibrary.LIBRARY_NS), "the Library metamodel is registered");
        assertTrue(registered.contains(SampleLibrary.PERSON_NS), "the referenced Person metamodel is registered");
        assertTrue(registry.isRegistered(SampleLibrary.LIBRARY_NS), "Library resolves by nsURI");
        assertTrue(registry.isRegistered(SampleLibrary.PERSON_NS), "Person resolves by nsURI (relative href resolved)");
    }

    @Test
    void mapsTheGutenbergInstanceToASubstantialProject() {
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);

        Project project = sample.toProject(registry);

        // The Gutenberg library is a large real model (thousands of writers/books, plus patrons of type Person).
        assertTrue(count(project.elementIds()) > 1000,
                "the sample maps to a substantial model, not an empty stub");
    }

    @Test
    void wrapsTheModelInABrowsableProjectStructure() {
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);

        Project project = sample.toProject(registry);

        // A Model node under the structure root — what the Model Explorer lists and the reflective editor opens.
        DirectoryFacade directory = new DirectoryFacade(new ProjectSpace("gutenberg-library", project));
        List<DirNode> top = directory.list("");
        assertEquals(1, top.size(), "one model node under the project root");
        assertEquals(NodeKind.MODEL, top.get(0).kind());
        assertEquals(SampleLibrary.MODEL_NAME, top.get(0).name());
    }

    /**
     * Opened as a live model, which is how the workbench shows it, the sample's resource has one root: the library.
     * It used to have 30,292, every writer, book and patron also standing beside the library that contains it,
     * because the sample's metamodels are loaded from {@code .ecore} files and their containments resolve proxies.
     * See {@code ALiveModelsRootsAreOnlyWhatNothingContainsTest} for the mechanism.
     */
    @Test
    void opensAsALiveModelWhoseOnlyRootIsTheLibrary() {
        SampleLibrary sample = new SampleLibrary();
        MetamodelRegistry registry = new MetamodelRegistry();
        sample.register(registry);
        Project project = sample.toProject(registry);

        XMIResource resource = StructuredEmfProject.of(project, List.of(
                        registry.resolve(SampleLibrary.LIBRARY_NS).orElseThrow(),
                        registry.resolve(SampleLibrary.PERSON_NS).orElseThrow()))
                .resourceFor(SampleLibrary.LIBRARY_NS);

        List<String> roots = new ArrayList<>();
        for (EObject root : resource.getContents()) {
            roots.add(root.eClass().getName());
        }
        assertEquals(List.of("Library"), roots, "the live sample's roots");
    }

    @Test
    void toProjectRequiresRegistrationFirst() {
        MetamodelRegistry empty = new MetamodelRegistry();

        assertThrows(IllegalStateException.class, () -> new SampleLibrary().toProject(empty),
                "mapping the instance without the metamodels registered is a clear error");
    }

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }
}
