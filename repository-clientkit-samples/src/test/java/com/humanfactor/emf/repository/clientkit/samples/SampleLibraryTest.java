package com.humanfactor.emf.repository.clientkit.samples;

import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.Set;
import org.junit.jupiter.api.Test;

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
