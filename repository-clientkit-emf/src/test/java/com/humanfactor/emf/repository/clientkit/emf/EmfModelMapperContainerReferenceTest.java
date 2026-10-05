package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceFactoryImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * {@link EmfModelMapper#toResource} must decide what is a resource root from the graph it built, not
 * from the source project's containment features.
 *
 * <p><b>The case where those two disagree is a metamodel migration</b>, which is why this went
 * unnoticed. A project records a reference by feature name; the metamodel the caller materializes it
 * against decides what that feature means. When the target metamodel makes the <em>opposite</em> of
 * that reference a containment — so the recorded reference is a <b>container</b> reference — wiring it
 * re-parents the object as a side effect. The source feature it came from is not a containment, so a
 * tally built while reading the source calls the object a root and adds it to
 * {@code resource.getContents()} as well.
 *
 * <p>An object cannot be in two places. The result was a resource whose contents list and containment
 * tree contradicted each other: {@code getAllContents()} visited such an object twice and
 * {@code getID()} returned {@code null} for it — so a write-back would have assigned it a fresh key.
 *
 * <p>The fixture is the smallest shape that reproduces it: a {@code Shelf} that contains {@code Book}s
 * through {@code Shelf.books}, whose eOpposite {@code Book.shelf} is the container end. The project
 * records only {@code Book.shelf} — exactly what a project written against an older metamodel, where
 * {@code shelf} was an ordinary reference and the books hung off the root, would contain.
 */
class EmfModelMapperContainerReferenceTest {

    private EPackage metamodel;
    private InMemoryProject project;

    @BeforeEach
    void setUp() {
        metamodel = shelfAndBooks();
        project = new InMemoryProject();

        ModelElement shelf = ModelElement.create(ModelElementId.fromString("shelf-1"), "Shelf");
        shelf.setAttribute("name", "Fiction");
        project.addElement(shelf);

        // Only the container end is recorded, and nothing says the shelf contains anything.
        ModelElement book = ModelElement.create(ModelElementId.fromString("book-1"), "Book");
        book.setAttribute("title", "Gormenghast");
        book.references("shelf").add(ModelElementId.fromString("shelf-1"));
        project.addElement(book);
    }

    @Test
    void anObjectAContainerReferenceReparentedIsNotAlsoAResourceRoot() {
        XMIResource resource = materialize();

        assertEquals(1, resource.getContents().size(),
                "only the shelf is a root; the book is inside it");
        assertEquals("Shelf", resource.getContents().get(0).eClass().getName());
    }

    @Test
    void andItIsWhereTheContainerReferenceSaysItIs() {
        XMIResource resource = materialize();
        EObject shelf = resource.getContents().get(0);

        EReference books = (EReference) shelf.eClass().getEStructuralFeature("books");
        List<?> held = (List<?>) shelf.eGet(books);
        assertEquals(1, held.size());

        EObject book = (EObject) held.get(0);
        assertSame(shelf, book.eContainer());
        assertEquals("books", book.eContainmentFeature().getName());
    }

    @Test
    void soNothingIsVisitedTwiceAndNoIdIsLost() {
        // The two symptoms the contradiction produced, and the reason it mattered: an object whose
        // XMI id has gone would be given a new key the next time the project is written back.
        XMIResource resource = materialize();

        Set<EObject> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        int visits = 0;
        for (var it = resource.getAllContents(); it.hasNext(); ) {
            distinct.add((EObject) it.next());
            visits++;
        }

        assertEquals(distinct.size(), visits, "no object is reachable twice");
        assertEquals(2, distinct.size());
        for (EObject each : distinct) {
            assertNotNull(resource.getID(each),
                    "every object keeps its key: " + each.eClass().getName());
        }
    }

    private XMIResource materialize() {
        ResourceSet resourceSet = new ResourceSetImpl();
        resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap()
                .put("*", new XMIResourceFactoryImpl());
        resourceSet.getPackageRegistry().put(metamodel.getNsURI(), metamodel);
        XMIResource resource = (XMIResource) resourceSet.createResource(URI.createURI("shelf.xmi"));
        return new EmfModelMapper().toResource(project, metamodel, resource);
    }

    /** {@code Shelf.books} containment with {@code Book.shelf} as its container end. */
    private static EPackage shelfAndBooks() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("shelving");
        pkg.setNsURI("https://example.org/metamodels/shelving/2");
        pkg.setNsPrefix("shelving");

        EClass shelf = f.createEClass();
        shelf.setName("Shelf");
        EClass book = f.createEClass();
        book.setName("Book");

        EAttribute shelfName = f.createEAttribute();
        shelfName.setName("name");
        shelfName.setEType(EcorePackage.eINSTANCE.getEString());
        shelf.getEStructuralFeatures().add(shelfName);

        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.eINSTANCE.getEString());
        book.getEStructuralFeatures().add(title);

        EReference books = f.createEReference();
        books.setName("books");
        books.setEType(book);
        books.setUpperBound(-1);
        books.setContainment(true);
        shelf.getEStructuralFeatures().add(books);

        EReference backToShelf = f.createEReference();
        backToShelf.setName("shelf");
        backToShelf.setEType(shelf);
        backToShelf.setLowerBound(0);
        backToShelf.setUpperBound(1);
        book.getEStructuralFeatures().add(backToShelf);

        books.setEOpposite(backToShelf);
        backToShelf.setEOpposite(books);

        pkg.getEClassifiers().add(shelf);
        pkg.getEClassifiers().add(book);
        return pkg;
    }
}
