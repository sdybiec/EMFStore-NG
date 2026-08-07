package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EMF {@code FeatureMap} support at the model boundary (spec §4.1). The real {@code library230} metamodel's
 * {@code Library.books} is a feature-map group whose {@code borrowedBooks}/{@code returnedBooks} members are
 * contained {@code Book}s. The ordered, interleaved group round-trips through {@code toProject}/{@code toResource}
 * and XMI (each entry carried as its member-feature name + a reference to the contained Book), and live edits are
 * recorded as {@link FeatureMapOperation}s alongside the contained Book's create/delete.
 */
class EmfFeatureMapMappingTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage pkg;
    private EClass libraryClass;
    private EClass bookClass;
    private EClass writerClass;
    private EStructuralFeature borrowedBooks;
    private EStructuralFeature returnedBooks;

    @BeforeEach
    void setUp() throws Exception {
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library230.ecore").toURI())
                .toAbsolutePath().toString());
        pkg = mapper.loadMetamodel(rs, ecoreUri).get(0);
        libraryClass = (EClass) pkg.getEClassifier("Library");
        bookClass = (EClass) pkg.getEClassifier("Book");
        writerClass = (EClass) pkg.getEClassifier("Writer");
        borrowedBooks = libraryClass.getEStructuralFeature("borrowedBooks");
        returnedBooks = libraryClass.getEStructuralFeature("returnedBooks");
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @SuppressWarnings("unchecked")
    private EObject book(XMIResource resource, String bookId, String name, EObject author) {
        EObject book = EcoreUtil.create(bookClass);
        resource.setID(book, bookId);
        book.eSet(bookClass.getEStructuralFeature("name"), name);
        book.eSet(bookClass.getEStructuralFeature("author"), author);
        return book;
    }

    @SuppressWarnings("unchecked")
    @Test
    void aFeatureMapGroupRoundTripsThroughProjectAndBackToEmf() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("lib.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        EObject writer = EcoreUtil.create(writerClass);
        resource.setID(writer, "w1");
        ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature("writers"))).add(writer);

        // Interleave the two members: borrowed(b1), returned(b2), borrowed(b3).
        ((EList<EObject>) library.eGet(borrowedBooks)).add(book(resource, "b1", "A", writer));
        ((EList<EObject>) library.eGet(returnedBooks)).add(book(resource, "b2", "B", writer));
        ((EList<EObject>) library.eGet(borrowedBooks)).add(book(resource, "b3", "C", writer));

        Project project = mapper.toProject(resource);
        List<FeatureMapEntry> books = project.element(id("lib")).featureMap("books");
        assertEquals(List.of(
                        FeatureMapEntry.ref("borrowedBooks", id("b1")),
                        FeatureMapEntry.ref("returnedBooks", id("b2")),
                        FeatureMapEntry.ref("borrowedBooks", id("b3"))),
                books, "the group preserves member + order + interleaving");
        assertEquals("A", project.element(id("b1")).getAttribute("name"), "the contained Book is a real element");

        XMIResource rebuilt =
                mapper.toResource(project, pkg, mapper.newResourceSet(pkg), URI.createURI("rebuilt.xmi"));
        assertEquals(project, mapper.toProject(rebuilt), "the project round-trips identically");
    }

    @SuppressWarnings("unchecked")
    @Test
    void theGroupSurvivesAnXmiRoundTrip() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("lib.xmi"));
        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        EObject writer = EcoreUtil.create(writerClass);
        resource.setID(writer, "w1");
        ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature("writers"))).add(writer);
        ((EList<EObject>) library.eGet(borrowedBooks)).add(book(resource, "b1", "A", writer));

        Project original = mapper.toProject(resource);
        String xmi = mapper.toXmi(resource);
        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(pkg), URI.createURI("lib.xmi"), xmi);
        assertEquals(original, mapper.toProject(reloaded));
    }

    @SuppressWarnings("unchecked")
    @Test
    void aLiveFeatureMapAddIsRecordedWithTheContainedCreate() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject library = EcoreUtil.create(libraryClass);
        resource.getContents().add(library);                    // Create(library)
        EObject writer = EcoreUtil.create(writerClass);
        ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature("writers"))).add(writer); // Create(writer)
        EObject b1 = EcoreUtil.create(bookClass);
        b1.eSet(bookClass.getEStructuralFeature("name"), "A");
        b1.eSet(bookClass.getEStructuralFeature("author"), writer);
        ((EList<EObject>) library.eGet(borrowedBooks)).add(b1); // Create(b1) + FeatureMapOperation add

        List<FeatureMapOperation> fmOps = ps.pendingOperations().stream()
                .filter(o -> o instanceof FeatureMapOperation).map(o -> (FeatureMapOperation) o).toList();
        assertEquals(1, fmOps.size(), "exactly one feature-map op — the member view is not double-recorded");
        FeatureMapOperation add = fmOps.get(0);
        assertTrue(add.isAdd());
        assertEquals("books", add.featureName());
        assertEquals("borrowedBooks", add.entry().feature());
        assertInstanceOf(MapValue.class, add.entry().value());
        assertTrue(add.entry().isReference(), "a containment member entry references the contained Book");
        assertTrue(ps.pendingOperations().stream().anyMatch(o -> o instanceof CreateDeleteOperation cd
                && !cd.isDelete() && cd.elements().stream().anyMatch(e -> "Book".equals(e.type()))),
                "the contained Book is created");

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed, "replaying every recorded op reproduces the model");
    }

    // ---- helpers ---------------------------------------------------------------

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }
}
