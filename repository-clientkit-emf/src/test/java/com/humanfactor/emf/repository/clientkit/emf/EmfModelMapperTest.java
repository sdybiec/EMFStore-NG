package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The EMF binding: mapping a real EMF resource ⇄ the repository's {@link Project}. */
class EmfModelMapperTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final ModelElementId bookId = ModelElementId.fromString("book");
    private final ModelElementId authorId = ModelElementId.fromString("author");

    private EPackage library;

    @BeforeEach
    void setUp() {
        library = buildLibraryMetamodel();
    }

    /** library: Book{title:EString, authors:Author[* containment]} · Author{name:EString} */
    private EPackage buildLibraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI("http://example.org/library");
        lib.setNsPrefix("lib");

        EClass author = f.createEClass();
        author.setName("Author");
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        author.getEStructuralFeatures().add(name);

        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        EReference authors = f.createEReference();
        authors.setName("authors");
        authors.setEType(author);
        authors.setContainment(true);
        authors.setUpperBound(-1);
        book.getEStructuralFeatures().add(authors);

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(author);
        return lib;
    }

    private Project sampleProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(bookId, "Book");
        book.setAttribute("title", "EMF");
        book.references("authors").add(authorId);
        p.addElement(book);
        ModelElement author = ModelElement.create(authorId, "Author");
        author.setAttribute("name", "Ed");
        p.addElement(author);
        return p;
    }

    private EObject find(XMIResource resource, String eClassName) {
        var it = resource.getAllContents();
        while (it.hasNext()) {
            EObject eo = it.next();
            if (eo.eClass().getName().equals(eClassName)) {
                return eo;
            }
        }
        throw new AssertionError("no " + eClassName + " in resource");
    }

    @Test
    void projectMapsToEmfObjects() {
        ResourceSet rs = mapper.newResourceSet(library);
        XMIResource resource = mapper.toResource(sampleProject(), library, rs, URI.createURI("mem.xmi"));

        EObject book = find(resource, "Book");
        assertEquals("EMF", book.eGet(book.eClass().getEStructuralFeature("title")));
        @SuppressWarnings("unchecked")
        List<EObject> authors = (List<EObject>) book.eGet(book.eClass().getEStructuralFeature("authors"));
        assertEquals(1, authors.size());
        assertEquals("Ed", authors.get(0).eGet(authors.get(0).eClass().getEStructuralFeature("name")));
    }

    @Test
    void emfResourceMapsBackToProjectPreservingIdentity() {
        ResourceSet rs = mapper.newResourceSet(library);
        XMIResource resource = mapper.toResource(sampleProject(), library, rs, URI.createURI("mem.xmi"));

        Project roundTripped = mapper.toProject(resource);
        assertEquals(sampleProject(), roundTripped); // same ids, types, attributes, references
    }

    @Test
    void operationsAppliedToTheMappedProjectDriveTheEmfModel() {
        ResourceSet rs = mapper.newResourceSet(library);
        Project project = mapper.toProject(
                mapper.toResource(sampleProject(), library, rs, URI.createURI("a.xmi")));

        // an ordinary operation on the metamodel-agnostic project...
        new AttributeOperation(bookId, "title", "EMF", "EMF, 2nd ed").apply(project);

        // ...materializes to the EMF model with the new value
        XMIResource out = mapper.toResource(project, library, mapper.newResourceSet(library), URI.createURI("b.xmi"));
        EObject book = find(out, "Book");
        assertEquals("EMF, 2nd ed", book.eGet(book.eClass().getEStructuralFeature("title")));
    }

    @Test
    void xmiSerializationRoundTrip() {
        ResourceSet rs = mapper.newResourceSet(library);
        XMIResource resource = mapper.toResource(sampleProject(), library, rs, URI.createURI("mem.xmi"));
        String xmi = mapper.toXmi(resource);

        // reload the XMI into a fresh resource set and map back to a project
        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(library), URI.createURI("mem.xmi"), xmi);
        assertEquals(sampleProject(), mapper.toProject(reloaded));
    }
}
