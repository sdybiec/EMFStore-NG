package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import org.junit.jupiter.api.Test;

/** Derivation of a project's single metamodel id from its reserved structure (ADR 0008). */
class ProjectMetamodelTest {

    private static final String LIBRARY = "http://example.org/library";
    private static final String PERSON = "http://example.org/person";

    private static ModelElement model(String id, String nsUri) {
        ModelElement element = ModelElement.create(ModelElementId.fromString(id), "Model");
        if (nsUri != null) {
            element.setAttribute(Structure.METAMODEL_NS_URI, nsUri);
        }
        return element;
    }

    @Test
    void returnsTheIdWhenaSingleModelRecordsone() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(model("m1", LIBRARY));
        project.addElement(ModelElement.create(ModelElementId.fromString("plain"), "Book")); // no metamodel attr
        assertEquals(LIBRARY, ProjectMetamodel.idOf(project));
    }

    @Test
    void returnsTheIdWhenEveryModelAgrees() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(model("m1", LIBRARY));
        project.addElement(model("m2", LIBRARY));
        assertEquals(LIBRARY, ProjectMetamodel.idOf(project));
    }

    @Test
    void returnsNullWhenModelsDisagree() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(model("m1", LIBRARY));
        project.addElement(model("m2", PERSON));
        assertNull(ProjectMetamodel.idOf(project)); // mixed-metamodel project has no single id
    }

    @Test
    void returnsNullWhenNoModelRecordsone() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("plain"), "Book"));
        assertNull(ProjectMetamodel.idOf(project));
    }

    @Test
    void ignoresaBlankMetamodelAttribute() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(model("m1", "  "));
        assertNull(ProjectMetamodel.idOf(project));
    }
}
