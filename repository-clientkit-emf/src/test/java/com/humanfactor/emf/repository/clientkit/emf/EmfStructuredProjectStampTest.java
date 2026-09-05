package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;
import org.junit.jupiter.api.Test;

/**
 * A structured EMF project records both halves of its metamodel stamp.
 *
 * <h2>Why this did not exist</h2>
 * {@code toStructuredProject} and {@code addEmptyModel} are where the two attributes a project carries its
 * metamodel in are written, and every test that drove either of them lived in {@code com.vellum.workbench.tests} —
 * a bundle {@code repository-rcp} declares only under the {@code tycho} profile. So the default build never ran
 * them. The only test asserting {@link Structure#CONTENT_TYPE} at all was {@code ProjectMetamodelTest}, which sets
 * the attribute by hand: it covers the <em>reader</em>, and the writer had nothing.
 *
 * <p>Measured rather than assumed: deleting the content-type half of the stamp broke no test in the default build.
 * The nsURI half is asserted (over the wire, in the integration suite), so the failure would have been the quiet
 * one — a project that reads as <em>legacy</em>, taking the ADR 0008 path forever while looking entirely healthy.
 */
class EmfStructuredProjectStampTest {

    private static final String NS_URI = "http://example.org/stamped/1.0";

    @Test
    void aStructuredProjectCarriesBothTheContentTypeAndTheLegacyNsUri() {
        Project project = new EmfModelMapper().toStructuredProject(resource(), "Notes", NS_URI);

        ModelElement modelNode = modelNodeOf(project);
        assertEquals("emf:" + NS_URI, modelNode.getAttribute(Structure.CONTENT_TYPE),
                "ADR 0014's content-type is what a reader prefers; without it the project reads as legacy forever");
        assertEquals(NS_URI, modelNode.getAttribute(Structure.METAMODEL_NS_URI),
                "ADR 0008's nsURI is what a reader that predates the content-type uses");

        assertEquals("emf:" + NS_URI, ProjectMetamodel.contentTypeOf(project),
                "and the neutral reader derives the same content-type the stamp wrote");
        assertEquals(NS_URI, ProjectMetamodel.idOf(project));
        assertEquals(ContentType.SCHEME_EMF, ContentType.parse(ProjectMetamodel.contentTypeOf(project)).scheme());
    }

    /** A project shared with no metamodel id carries no stamp — the branch that must not write half of one. */
    @Test
    void withoutAnNsUriNothingIsStamped() {
        Project project = new EmfModelMapper().toStructuredProject(resource(), "Notes", null);

        ModelElement modelNode = modelNodeOf(project);
        assertEquals(null, modelNode.getAttribute(Structure.CONTENT_TYPE));
        assertEquals(null, modelNode.getAttribute(Structure.METAMODEL_NS_URI));
        assertEquals(null, ProjectMetamodel.contentTypeOf(project));
    }

    /** The one reserved-structure {@code Model} node the mapper creates for the resource's root. */
    @SuppressWarnings("PMD")
    private static ModelElement modelNodeOf(Project project) {
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (element != null && "Model".equals(element.type())) {
                return element;
            }
        }
        throw new AssertionError("no reserved-structure Model node was created; this test is reading nothing");
    }

    private static XMIResource resource() {
        EPackage metamodel = EcoreFixtures.packageNamed("stamped", NS_URI, "Note", "title");
        EClass note = (EClass) metamodel.getEClassifier("Note");
        EObject root = EcoreFactory.eINSTANCE.create(note);
        XMIResource resource = new XMIResourceImpl();
        resource.getContents().add(root);
        return resource;
    }
}
