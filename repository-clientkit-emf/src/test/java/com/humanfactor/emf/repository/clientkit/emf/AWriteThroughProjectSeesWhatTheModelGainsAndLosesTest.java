package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * <b>A write-through project holds what its model holds, including what was created or deleted by editing the model
 * directly.</b>
 *
 * <p>Over a write-through {@link EmfProject} a recorder records an edit and does not apply it, because the model
 * already is the project. For an attribute that is complete. For a create or a delete it was not: the project's
 * index of its objects was built when it was constructed and maintained only by its own {@code addElement} and
 * {@code removeElement}, so an object a user created in the model was in the resource and not in the project, and one
 * a user deleted stayed in the project. A remote edit to the new object then found nothing to edit, and was dropped
 * without a trace.
 *
 * <p>Found by slice 1 of the shared-model work: a convergence run whose client created a book by EMF did not hold that
 * book in its project, though the server did. {@code EmfDrivenConvergenceTest} could not see it, because it compares
 * the server's head with the <em>resource</em>, read back through the mapper, and never with the project.
 */
class AWriteThroughProjectSeesWhatTheModelGainsAndLosesTest {

    private static final EPackage PKG;
    private static final EClass SHELF;
    private static final EClass BOOK;
    private static final EAttribute TITLE;
    private static final EReference BOOKS;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        PKG = f.createEPackage();
        PKG.setName("seen");
        PKG.setNsURI("http://example.org/write-through-sees");
        PKG.setNsPrefix("seen");
        BOOK = f.createEClass();
        BOOK.setName("Book");
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        BOOK.getEStructuralFeatures().add(TITLE);
        SHELF = f.createEClass();
        SHELF.setName("Shelf");
        BOOKS = f.createEReference();
        BOOKS.setName("books");
        BOOKS.setEType(BOOK);
        BOOKS.setContainment(true);
        BOOKS.setUpperBound(-1);
        SHELF.getEStructuralFeatures().add(BOOKS);
        PKG.getEClassifiers().add(BOOK);
        PKG.getEClassifiers().add(SHELF);
    }

    @Test
    void anObjectCreatedInTheModelIsInTheProjectAndTakesARemoteEdit() {
        Model model = new Model();
        EObject book = EcoreUtil.create(BOOK);
        model.resource.setID(book, "new-book");
        book.eSet(TITLE, "created in the model");
        model.books().add(book);

        ModelElementId id = ModelElementId.fromString("new-book");
        assertTrue(model.project.contains(id), "the project does not hold an object the user created in the model");
        new AttributeOperation(id, "title", "created in the model", "edited remotely").apply(model.project);
        assertEquals("edited remotely", book.eGet(TITLE), "a remote edit to the new object did not reach it");
        model.assertTheProjectIsTheModel();
    }

    @Test
    void anObjectDeletedInTheModelIsGoneFromTheProject() {
        Model model = new Model();
        EcoreUtil.delete(model.resource.getEObject("b1"));

        assertFalse(model.project.contains(ModelElementId.fromString("b1")),
                "the project still holds an object the user deleted in the model");
        model.assertTheProjectIsTheModel();
    }

    /** A shelf of two books, as a write-through project with a recorder over it, the way a live editor has one. */
    private static final class Model {
        final EmfModelMapper mapper = new EmfModelMapper();
        final XMIResource resource = (XMIResource) mapper.newResourceSet(PKG).createResource(URI.createURI("m.xmi"));
        final EmfProject project;
        final ProjectSpace space;

        Model() {
            EObject shelf = EcoreUtil.create(SHELF);
            resource.setID(shelf, "shelf");
            resource.getContents().add(shelf);
            for (String id : List.of("b0", "b1")) {
                EObject book = EcoreUtil.create(BOOK);
                book.eSet(TITLE, id);
                books(shelf).add(book);
                resource.setID(book, id);
            }
            project = new EmfProject(resource, PKG);
            space = new ProjectSpace("p", project);
            new NotificationChangeRecorder(resource).install(() -> space);
        }

        EList<EObject> books() {
            return books(resource.getEObject("shelf"));
        }

        @SuppressWarnings("unchecked")
        private static EList<EObject> books(EObject shelf) {
            return (EList<EObject>) shelf.eGet(BOOKS);
        }

        /** The project, read as a project, equals the model, read back from the resource. */
        void assertTheProjectIsTheModel() {
            List<String> differences = ProjectDigest.differences(mapper.toProject(resource), project, 5);
            assertTrue(differences.isEmpty(), "the project differs from its own model:\n  "
                    + String.join("\n  ", differences));
        }
    }
}
