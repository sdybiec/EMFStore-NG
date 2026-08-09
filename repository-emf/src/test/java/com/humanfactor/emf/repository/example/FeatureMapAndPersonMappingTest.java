package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the mapper's two advanced-metamodel capabilities on the real {@code library220} schema
 * (spec §6.1): the {@code Library.books} <b>feature-map group</b> with its derived
 * {@code borrowedBooks}/{@code returnedBooks} containment subsets, and the <b>external {@code Person}</b>
 * {@code patrons} reference into a separate metamodel. Both must survive the EMF ⇄ {@code Project}
 * round trip the whole system is built on — the feature-map group mapping as a first-class
 * {@code featureMap("books")} of ordered {@code (member, value)} entries (each subset is a member name,
 * and interleaving across subsets is preserved), and the cross-metamodel Person type reconstructing by
 * name even though it lives in a package the {@code Library}'s own package only reaches through a reference.
 */
class FeatureMapAndPersonMappingTest {

    private final ModelElementId library = ModelElementId.fromString("library");
    private final ModelElementId borrowed0 = ModelElementId.fromString("b0");
    private final ModelElementId returned0 = ModelElementId.fromString("r0");
    private final ModelElementId patron0 = ModelElementId.fromString("p0");

    /** A small hand-built instance: one borrowed book, one returned book, one Person patron. */
    @Test
    void featureMapSubsetsAndExternalPersonRoundTrip() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        EPackage pkg = GutenbergLibrary.metamodel(mapper, rs);
        EClass libraryClass = (EClass) pkg.getEClassifier("Library");
        EClass bookClass = (EClass) pkg.getEClassifier("Book");
        EClass writerClass = (EClass) pkg.getEClassifier("Writer");
        EClass personClass = ((EReference) libraryClass.getEStructuralFeature("patrons")).getEReferenceType();

        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("small.library"));
        EObject lib = create(resource, libraryClass, "library");
        resource.getContents().add(lib);
        EObject writer = create(resource, writerClass, "w0");
        list(lib, "writers").add(writer);
        EObject borrowedBook = create(resource, bookClass, "b0");
        borrowedBook.eSet(bookClass.getEStructuralFeature("title"), "A Borrowed Tale");
        borrowedBook.eSet(bookClass.getEStructuralFeature("author"), writer);
        list(lib, "borrowedBooks").add(borrowedBook);
        EObject returnedBook = create(resource, bookClass, "r0");
        returnedBook.eSet(bookClass.getEStructuralFeature("title"), "A Returned Tale");
        returnedBook.eSet(bookClass.getEStructuralFeature("author"), writer);
        list(lib, "returnedBooks").add(returnedBook);
        EObject person = create(resource, personClass, "p0");
        person.eSet(personClass.getEStructuralFeature("firstName"), "Sasha");
        person.eSet(personClass.getEStructuralFeature("lastName"), "Titus");
        list(lib, "patrons").add(person);

        // EMF -> Project: the feature-map group maps as an ordered entry list keyed by member; the patron is
        // a Person (patrons is an ordinary containment reference, not part of the group).
        Project project = mapper.toProject(resource);
        ModelElement libEl = project.element(library);
        List<FeatureMapEntry> books = libEl.featureMap("books");
        assertTrue(books.contains(FeatureMapEntry.ref("borrowedBooks", borrowed0)));
        assertTrue(books.contains(FeatureMapEntry.ref("returnedBooks", returned0)));
        assertTrue(libEl.references("patrons").contains(patron0));
        assertEquals("Person", project.element(patron0).type());
        assertEquals("Sasha", project.element(patron0).getAttribute("firstName"));

        // Project -> EMF (fresh resource set, only the schema pre-loaded): everything reconstructs,
        // including the external Person type resolved by name across metamodels.
        ResourceSet rs2 = mapper.newResourceSet();
        EPackage pkg2 = GutenbergLibrary.metamodel(mapper, rs2);
        XMIResource rebuilt = mapper.toResource(project, pkg2, rs2, URI.createURI("rebuilt.library"));
        EObject lib2 = rebuilt.getEObject("library");
        assertEquals(1, list(lib2, "borrowedBooks").size());
        assertEquals(1, list(lib2, "returnedBooks").size());
        EObject book2 = list(lib2, "borrowedBooks").get(0);
        assertEquals("A Borrowed Tale", book2.eGet(book2.eClass().getEStructuralFeature("title")));
        EObject person2 = rebuilt.getEObject("p0");
        assertNotNull(person2);
        assertEquals("Person", person2.eClass().getName());
        assertEquals("http://www.humanfactor.com/Person/1.1.0", person2.eClass().getEPackage().getNsURI());
        assertEquals("Titus", person2.eGet(person2.eClass().getEStructuralFeature("lastName")));
    }

    /** The vendored full corpus exposes its feature-map split and its Person patrons through the mapper. */
    @Test
    void vendoredCorpusExposesSubsetsAndPatrons() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, rs);
        Project project = mapper.toProject(GutenbergLibrary.load(mapper, rs));

        ModelElement libEl = project.element(library);
        List<FeatureMapEntry> books = libEl.featureMap("books");
        assertEquals(2257, books.stream().filter(e -> e.feature().equals("borrowedBooks")).count());
        assertEquals(20308, books.stream().filter(e -> e.feature().equals("returnedBooks")).count());
        assertEquals(522, libEl.references("patrons").size());
        assertTrue(books.contains(FeatureMapEntry.ref("borrowedBooks", ModelElementId.fromString("b0")))); // b0 borrowed
        assertEquals("Person", project.element(patron0).type());
        assertEquals("Titus", project.element(patron0).getAttribute("lastName"));
    }

    private static EObject create(XMIResource resource, EClass eClass, String id) {
        EObject eo = EcoreUtil.create(eClass);
        resource.setID(eo, id);
        return eo;
    }

    @SuppressWarnings("unchecked")
    private static EList<EObject> list(EObject eo, String feature) {
        return (EList<EObject>) eo.eGet(eo.eClass().getEStructuralFeature(feature));
    }
}
