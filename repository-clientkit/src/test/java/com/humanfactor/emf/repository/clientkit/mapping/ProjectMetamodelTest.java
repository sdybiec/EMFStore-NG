package com.humanfactor.emf.repository.clientkit.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** Derivation of a project's metamodel id (ADR 0008) and metamodel-neutral content-types (ADR 0014) from its structure. */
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

    /** A model node carrying the neutral CONTENT_TYPE attribute (and, dual-written, the legacy nsURI). */
    private static ModelElement typed(String id, String contentType, String nsUri) {
        ModelElement element = model(id, nsUri);
        if (contentType != null) {
            element.setAttribute(Structure.CONTENT_TYPE, contentType);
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

    // ---- contentTypesOf (ADR 0014) -------------------------------------------------------------------------------

    @Test
    void contentTypesReadsTheNeutralAttribute() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(typed("m1", "emf:" + LIBRARY, LIBRARY)); // dual-written, as the mapper does
        assertEquals(Set.of(ContentType.of("emf", LIBRARY)), ProjectMetamodel.contentTypesOf(project));
    }

    @Test
    void contentTypesFallBackToTheLegacyNsUri() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(model("m1", LIBRARY)); // legacy: only METAMODEL_NS_URI, no CONTENT_TYPE
        assertEquals(Set.of(ContentType.of("emf", LIBRARY)), ProjectMetamodel.contentTypesOf(project),
                "a bare nsURI is read as emf:<nsUri>");
    }

    @Test
    void contentTypesDedupeAcrossAgreeingModels() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(typed("m1", "emf:" + LIBRARY, LIBRARY));
        project.addElement(typed("m2", "emf:" + LIBRARY, LIBRARY));
        assertEquals(Set.of(ContentType.of("emf", LIBRARY)), ProjectMetamodel.contentTypesOf(project));
    }

    @Test
    void contentTypesRepresentHeterogeneousProjects() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(typed("m1", "emf:" + LIBRARY, LIBRARY));
        project.addElement(typed("m2", "rubric:acme/order; v=3", null)); // a different family, no nsURI
        assertEquals(Set.of(ContentType.of("emf", LIBRARY),
                        ContentType.of("rubric", "acme/order", java.util.Map.of("v", "3"))),
                ProjectMetamodel.contentTypesOf(project));
    }

    @Test
    void contentTypesEmptyWhenNoneRecorded() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("plain"), "Book"));
        assertTrue(ProjectMetamodel.contentTypesOf(project).isEmpty());
    }

    /**
     * Re-stamping an upgraded project (ADR 0014 phase 6) rewrites both attributes on every model node that already
     * carried one, and reports how many — a flow that upgraded a project and re-stamped nothing has found a project
     * recording no schema at all, which is a different situation from a successful re-stamp.
     */
    @Test
    void reStampsEveryNodeThatAlreadyCarriedAStamp() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(typed("m1", "cambium:" + LIBRARY + "; v=1", LIBRARY));
        project.addElement(model("m2", LIBRARY)); // legacy: the nsURI alone
        ContentType upgraded = ContentType.of("cambium", LIBRARY, java.util.Map.of("v", "2"));

        assertEquals(2, ProjectMetamodel.restamp(project, upgraded));

        assertEquals(upgraded.format(), ProjectMetamodel.contentTypeOf(project));
        assertEquals(Set.of(upgraded), ProjectMetamodel.contentTypesOf(project));
        assertEquals(LIBRARY, project.element(ModelElementId.fromString("m2"))
                .getAttribute(Structure.METAMODEL_NS_URI), "the legacy attribute is dual-written, as stamp() does");
    }

    /**
     * A node with no stamp is not a model node of this project's schema — a directory, or a family that records none
     * — so re-stamping it would invent a claim nobody made.
     */
    @Test
    void reStampingInventsNoStampWhereThereWasNone() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("dir"), "Directory"));

        assertEquals(0, ProjectMetamodel.restamp(project, ContentType.of("emf", LIBRARY)));

        assertNull(project.element(ModelElementId.fromString("dir")).getAttribute(Structure.CONTENT_TYPE));
        assertTrue(ProjectMetamodel.contentTypesOf(project).isEmpty());
    }
}
