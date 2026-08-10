package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The write-through EMF-backed Project: operations mutate real EObjects (spec §4.1). */
class EmfProjectTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId bookId = ModelElementId.fromString("book");
    private final ModelElementId authorId = ModelElementId.fromString("author");

    private EPackage library;
    private EClass bookClass;
    private EClass authorClass;
    private EStructuralFeature title;
    private EStructuralFeature name;
    private EStructuralFeature authors; // containment, many
    private EStructuralFeature editor;  // single cross-ref

    private XMIResource resource;
    private EmfProject project;

    @BeforeEach
    void setUp() {
        library = buildMetamodel();
        ResourceSet rs = mapper.newResourceSet(library);
        resource = (XMIResource) rs.createResource(URI.createURI("wt.xmi"));

        // seed a Book EObject in the resource
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, "book");
        resource.getContents().add(book);

        project = new EmfProject(resource, library);
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/wt");
        lib.setNsPrefix("lib");

        authorClass = f.createEClass();
        authorClass.setName("Author");
        EAttribute an = f.createEAttribute();
        an.setName("name");
        an.setEType(EcorePackage.Literals.ESTRING);
        authorClass.getEStructuralFeatures().add(an);

        bookClass = f.createEClass();
        bookClass.setName("Book");
        EAttribute bt = f.createEAttribute();
        bt.setName("title");
        bt.setEType(EcorePackage.Literals.ESTRING);
        bookClass.getEStructuralFeatures().add(bt);
        EReference au = f.createEReference();
        au.setName("authors");
        au.setEType(authorClass);
        au.setContainment(true);
        au.setUpperBound(-1);
        bookClass.getEStructuralFeatures().add(au);
        EReference ed = f.createEReference();
        ed.setName("editor");
        ed.setEType(authorClass);
        bookClass.getEStructuralFeatures().add(ed);

        lib.getEClassifiers().add(bookClass);
        lib.getEClassifiers().add(authorClass);

        this.title = bt;
        this.name = an;
        this.authors = au;
        this.editor = ed;
        return lib;
    }

    private EObject book() {
        return resource.getEObject("book");
    }

    @Test
    void attributeOperationWritesThroughToTheEObject() {
        new AttributeOperation(bookId, "title", null, "EMF").apply(project);
        assertEquals("EMF", book().eGet(title));

        new AttributeOperation(bookId, "title", "EMF", null).apply(project); // unset
        assertNull(book().eGet(title));
    }

    @SuppressWarnings("unchecked")
    @Test
    void createAndReferenceOperationsBuildTheEmfModel() {
        // create an Author element, then link it as a contained author and as editor
        ModelElement author = ModelElement.create(authorId, "Author");
        author.setAttribute("name", "Ed");
        new CreateDeleteOperation(author, false).apply(project);
        new MultiReferenceOperation(bookId, "authors", true, 0, List.of(authorId)).apply(project);
        new SingleReferenceOperation(bookId, "editor", null, authorId).apply(project);

        EObject authorEo = resource.getEObject("author");
        assertEquals("Ed", authorEo.eGet(name));
        List<EObject> authorList = (List<EObject>) book().eGet(authors);
        assertEquals(1, authorList.size());
        assertSame(authorEo, authorList.get(0));     // containment holds the author
        assertSame(authorEo, book().eGet(editor));    // and it is also the editor
    }

    @Test
    void recordedOperationsReplayOntoAnEmfProjectReproducingState() {
        // record edits on one EMF model...
        var ps = new com.humanfactor.emf.repository.client.ProjectSpace("p", new InMemoryProject());
        var recorder = new NotificationChangeRecorder(resource);
        recorder.install(ps);
        new AttributeOperation(bookId, "title", null, "Vellum").apply(project);
        ModelElement author = ModelElement.create(authorId, "Author");
        author.setAttribute("name", "Ed");
        new CreateDeleteOperation(author, false).apply(project);
        new MultiReferenceOperation(bookId, "authors", true, 0, List.of(authorId)).apply(project);

        // ...and replay them onto a fresh EMF-backed project built on a new resource.
        ResourceSet rs2 = mapper.newResourceSet(library);
        XMIResource r2 = (XMIResource) rs2.createResource(URI.createURI("wt2.xmi"));
        EObject seedBook = EcoreUtil.create(bookClass);
        r2.setID(seedBook, "book");
        r2.getContents().add(seedBook);
        EmfProject replay = new EmfProject(r2, library);

        for (var op : ps.pendingOperations()) {
            op.apply(replay);
        }
        // both EMF models now agree (compared as detached snapshots)
        assertEquals(project.copy(), replay.copy());
        assertEquals("Vellum", r2.getEObject("book").eGet(title));
    }
}
