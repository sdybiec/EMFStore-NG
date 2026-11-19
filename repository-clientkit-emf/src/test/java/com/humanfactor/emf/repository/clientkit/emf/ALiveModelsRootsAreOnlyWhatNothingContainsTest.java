package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * <b>A live model's resource holds as roots exactly the elements nothing contains.</b>
 *
 * <p>Reported from the workbench: a new Gutenberg Library sample showed its writers both inside the library and as
 * siblings of it, and so were every book and patron, 30,291 objects at the top level that also had a container.
 * {@code EmfProject} creates each object as a root "until a containment reference re-parents it", and relied on EMF to
 * take it out of the resource's contents when one did. EMF does that only for a containment that does not resolve
 * proxies. A metamodel loaded from an {@code .ecore}, which is what a workbench user registers, gets
 * {@code resolveProxies=true} on every containment by default, and EMF then keeps the child in the resource's contents
 * as well, because it allows a contained object to be the root of another resource. The workbench's own tests use the
 * generated Extended Library, whose containments do not resolve proxies, and every neutral comparison of a live model
 * passed, because the project's elements were all correct: the extra roots exist only in the EMF resource, which is
 * what an editor shows.
 *
 * <p>Three paths build a live model's objects, and each is checked here on a metamodel loaded from an {@code .ecore}:
 * the bulk build, a create that arrives in containment order, and one whose children arrive before their container.
 * A fourth unbuilds: a container deleted while its children stay, who are then roots. And because moving an object
 * in or out of an XMI resource's contents clears its id, every case also checks that each element still answers to
 * the id it was created with.
 */
class ALiveModelsRootsAreOnlyWhatNothingContainsTest {

    private final EmfModelMapper mapper = new EmfModelMapper();
    private EPackage pkg;

    @BeforeEach
    void setUp() throws Exception {
        URI ecore = URI.createFileURI(Path.of(getClass().getResource("/models/library230.ecore").toURI())
                .toAbsolutePath().toString());
        pkg = mapper.loadMetamodel(mapper.newResourceSet(), ecore).get(0);
    }

    /** The ground: the premise is the default this test depends on, so it is asserted rather than assumed. */
    @Test
    void theContainmentsOfAMetamodelLoadedFromAnEcoreResolveProxies() {
        EReference writers = (EReference) ((EClass) pkg.getEClassifier("Library")).getEStructuralFeature("writers");
        assertEquals(true, writers.isContainment() && writers.isResolveProxies(),
                "library230.ecore's Library.writers no longer resolves proxies, so this class tests nothing");
    }

    @Test
    void theBulkBuildRootsOnlyTheLibrary() {
        StructuredEmfProject structured = StructuredEmfProject.of(library(), List.of(pkg));
        XMIResource resource = structured.resourceFor(pkg);

        assertEquals(List.of("lib"), roots(resource), "a live model built in bulk holds contained elements as roots too");
        assertEveryIdAnswers(resource, ALL);
    }

    @Test
    void aCreateInContainmentOrderRootsOnlyTheLibrary() {
        XMIResource resource = created(ALL);

        assertEquals(List.of("lib"), roots(resource), "a create that arrived container first left its children as roots too");
        assertEveryIdAnswers(resource, ALL);
    }

    @Test
    void aCreateWhoseChildrenArriveFirstRootsOnlyTheLibrary() {
        XMIResource resource = created(List.of("b3", "b1", "w1", "b2", "lib"));

        assertEquals(List.of("lib"), roots(resource),
                "a create whose children arrived before their container left them as roots too");
        assertEveryIdAnswers(resource, ALL);
    }

    @Test
    void aDeletedContainersChildrenThatStayAreRoots() {
        Project source = library();
        XMIResource resource = created(ALL);
        EmfProject live = new EmfProject(resource, pkg);
        new CreateDeleteOperation(List.of(source.elementForReading(ModelElementId.fromString("lib")).deepCopy()), true)
                .apply(live);

        assertEquals(Set.of("w1", "b1", "b2", "b3"), Set.copyOf(roots(resource)),
                "children whose container was deleted without them are not roots of the resource");
        assertEveryIdAnswers(resource, List.of("w1", "b1", "b2", "b3"));
    }

    /**
     * Taking an adopted element out of the roots is not a delete, and it stays watched. A recorder translates a root's
     * removal as a delete, and the settle that unroots an adopted element sends exactly that notification, so recorded
     * edits replayed without the element; and an {@code EContentAdapter} that dropped the element with the root would
     * miss every later edit to it. Both show in a replay of what was recorded.
     */
    @Test
    void anAdoptedElementIsNeitherRecordedAsDeletedNorUnwatched() {
        Project source = library();
        XMIResource resource = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("rec.xmi"));
        EmfProject live = new EmfProject(resource, pkg);
        ProjectSpace space = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(space);
        List<ModelElement> subtree = new ArrayList<>();
        for (String id : List.of("b3", "b1", "w1", "b2", "lib")) {
            subtree.add(source.elementForReading(ModelElementId.fromString(id)).deepCopy());
        }
        new CreateDeleteOperation(subtree, false).apply(live);
        EObject writer = resource.getEObject("w1");
        writer.eSet(writer.eClass().getEStructuralFeature("lastName"), "Shelley");

        InMemoryProject replayed = new InMemoryProject();
        for (var op : space.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(live.copy(), replayed, "what was recorded does not replay to the live model");
    }

    private static final List<String> ALL = List.of("lib", "w1", "b1", "b2", "b3");

    private XMIResource created(List<String> order) {
        Project source = library();
        XMIResource empty = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("live.xmi"));
        EmfProject live = new EmfProject(empty, pkg);
        List<ModelElement> subtree = new ArrayList<>();
        for (String id : order) {
            subtree.add(source.elementForReading(ModelElementId.fromString(id)).deepCopy());
        }
        new CreateDeleteOperation(subtree, false).apply(live);
        return empty;
    }

    /** Each id finds its object through the resource, and the object answers to it: neither map lost it on detach. */
    private static void assertEveryIdAnswers(XMIResource resource, List<String> expected) {
        for (String id : expected) {
            EObject eo = resource.getEObject(id);
            assertNotNull(eo, "the resource no longer finds '" + id + "'");
            assertEquals(id, resource.getID(eo), "'" + id + "' no longer carries its id");
        }
    }

    private static List<String> roots(XMIResource resource) {
        List<String> ids = new ArrayList<>();
        for (EObject root : resource.getContents()) {
            ids.add(resource.getID(root));
        }
        return ids;
    }

    /** A library holding a writer, and three books in its feature map, each written by that writer. */
    @SuppressWarnings("unchecked")
    private Project library() {
        XMIResource resource = (XMIResource) mapper.newResourceSet(pkg).createResource(URI.createURI("seed.xmi"));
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
}
