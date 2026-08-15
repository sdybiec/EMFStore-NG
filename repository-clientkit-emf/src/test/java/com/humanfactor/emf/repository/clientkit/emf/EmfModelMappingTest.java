package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.clientkit.mapping.ModelMapper;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import java.util.List;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;

/**
 * Conformance test for the EMF binding of the {@link ModelMapper} seam (ADR 0008): {@link EmfModelMapping} reports the
 * metamodel's nsURI as its id and satisfies the seam's round-trip law — a {@link Project} materialized to an EMF model
 * and captured back is equal element-for-element.
 */
class EmfModelMappingTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId AUTHOR = ModelElementId.fromString("author");

    /** library: Book{title:EString, authors:Author[* containment]} · Author{name:EString} */
    private static EPackage libraryMetamodel() {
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

    private static Project sampleProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "EMF");
        book.references("authors").add(AUTHOR);
        p.addElement(book);
        ModelElement author = ModelElement.create(AUTHOR, "Author");
        author.setAttribute("name", "Ed");
        p.addElement(author);
        return p;
    }

    @Test
    void metamodelIdIsTheNsUri() {
        ModelMapper<XMIResource> mapping = new EmfModelMapping(libraryMetamodel());
        assertEquals("http://example.org/library", mapping.metamodelId());
    }

    @Test
    void projectRoundTripsThroughTheSeam() {
        ModelMapper<XMIResource> mapping = new EmfModelMapping(libraryMetamodel());

        // toModel (checkout/open) then toProject (share/commit) must reproduce the project element-for-element.
        Project original = sampleProject();
        Project roundTripped = mapping.toProject(mapping.toModel(original));

        ModelElement book = roundTripped.element(BOOK);
        assertEquals("Book", book.type());
        assertEquals("EMF", book.getAttribute("title"));
        assertEquals(List.of(AUTHOR), book.references("authors"));

        ModelElement author = roundTripped.element(AUTHOR);
        assertEquals("Author", author.type());
        assertEquals("Ed", author.getAttribute("name"));
    }
}
