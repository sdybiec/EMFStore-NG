package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * <b>A live model holds every kind of feature the neutral project does, feature maps included</b>, whether it is
 * built from a project or receives an element through an operation.
 *
 * <p>{@link EmfProject#addElement} wrote single-valued attributes and plain references and nothing else: a feature
 * map's entries, a keyed map and a multi-valued attribute were dropped. Nothing noticed, because the editors build their
 * copies through the mapper, and every write-through test used a metamodel without those features. Slice 2 of the
 * shared-model work noticed: with spaces opened as {@link StructuredEmfProject}s, which were built element by element,
 * the generated EXTLibrary editor showed a library with no writers (they live in its {@code people} feature map).
 *
 * <p>Two paths, because both reach {@code addElement}: building a structured project from a project, and a create
 * arriving through an operation, which is how a peer's new library reaches a live model.
 */
class ALiveModelHoldsEveryKindOfFeatureTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private EPackage pkg;

    @BeforeEach
    void setUp() throws Exception {
        URI ecore = URI.createFileURI(Path.of(getClass().getResource("/models/library230.ecore").toURI())
                .toAbsolutePath().toString());
        pkg = mapper.loadMetamodel(mapper.newResourceSet(), ecore).get(0);
    }

    @Test
    void aStructuredProjectBuiltFromAProjectKeepsItsFeatureMaps() {
        Project base = library("seed.xmi");

        StructuredEmfProject structured = StructuredEmfProject.of(base, List.of(pkg));

        assertSame(base, structured, "a structured project built from it");
    }

    @Test
    void aCreateArrivingOnALiveModelKeepsItsFeatureMaps() {
        Project created = library("created.xmi");
        XMIResource empty = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("live.xmi"));
        EmfProject live = new EmfProject(empty, pkg);
        List<ModelElement> subtree = new ArrayList<>();
        for (ModelElementId id : created.elementIds()) {
            subtree.add(created.elementForReading(id).deepCopy());
        }

        new CreateDeleteOperation(subtree, false).apply(live);

        assertSame(created, live, "a live model that received the library through a create");
    }

    /**
     * The library and its writer first, the books last to first: each book arrives after the lists naming it were
     * written without it, and has to go where the intended order puts it. Two lists, two ways of going wrong. The
     * library's feature map, where it goes between kinds of book as well as among them: arrivals are inserted, not
     * rewritten in full (which made a large subtree create cubic), so this tests the insertion's position, not only
     * its presence. And the writer's {@code books}, the {@code eOpposite} of each book's {@code author}: EMF appends
     * the book to it the moment the book's author is written, so it held them last to first, while the neutral
     * project held them in order.
     */
    @Test
    void aCreatesListsKeepTheirOrderWhateverOrderTheirTargetsArriveIn() {
        Project created = library("reversed.xmi");
        XMIResource empty = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("live.xmi"));
        EmfProject live = new EmfProject(empty, pkg);
        List<ModelElement> subtree = new ArrayList<>();
        for (String id : List.of("lib", "w1", "b3", "b1", "b2")) {
            subtree.add(created.elementForReading(ModelElementId.fromString(id)).deepCopy());
        }

        new CreateDeleteOperation(subtree, false).apply(live);

        assertSame(created, live, "a live model whose library's books arrived last to first");
    }

    /** A library whose two kinds of book are interleaved in its {@code books} feature map, and a writer. */
    @SuppressWarnings("unchecked")
    private Project library(String name) {
        XMIResource resource = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI(name));
        EClass libraryClass = (EClass) pkg.getEClassifier("Library");
        EClass bookClass = (EClass) pkg.getEClassifier("Book");
        EClass writerClass = (EClass) pkg.getEClassifier("Writer");
        EObject library = EcoreUtil.create(libraryClass);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        EObject writer = EcoreUtil.create(writerClass);
        resource.setID(writer, "w1");
        ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature("writers"))).add(writer);
        int n = 0;
        for (String member : List.of("borrowedBooks", "returnedBooks", "borrowedBooks")) {
            EObject book = EcoreUtil.create(bookClass);
            resource.setID(book, "b" + ++n);
            book.eSet(bookClass.getEStructuralFeature("name"), "book " + n);
            book.eSet(bookClass.getEStructuralFeature("author"), writer);
            ((EList<EObject>) library.eGet(libraryClass.getEStructuralFeature(member))).add(book);
        }
        return mapper.toProject(resource);
    }

    private static void assertSame(Project expected, Project actual, String what) {
        List<String> differences = ProjectDigest.differences(expected, actual, 6);
        assertTrue(differences.isEmpty(), what + " lost or changed what the project holds:\n  "
                + String.join("\n  ", differences));
    }
}
