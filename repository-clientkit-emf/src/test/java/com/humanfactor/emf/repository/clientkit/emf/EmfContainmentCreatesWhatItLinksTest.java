package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A containment edit records the elements it links, and all of them — so replaying a commit reaches the model the
 * editor is looking at rather than a model with holes in it.
 *
 * <h2>The two holes</h2>
 * <b>A single-valued containment created nothing.</b> {@code SET} is the only shape a single-valued reference ever
 * takes, and the translation emitted a {@link SingleReferenceOperation} for it and nothing else, whatever the
 * reference was. So a child put into one was linked on the server and never created there, and one cleared out of
 * it was unlinked and left behind. The many-valued path had emitted the create and the delete from the beginning;
 * nothing paired the two paths to notice that the other had never been given them.
 *
 * <p><b>A subtree created only its root.</b> {@link CreateDeleteOperation} has always been documented as the
 * element "together with its contents", and takes a list to carry them; every caller passed one element. A builder
 * that fills a child before attaching it — the ordinary shape, and the one that fires no notification for the
 * children because nothing is observing them yet — therefore recorded a root whose containment links pointed at
 * elements that did not exist.
 *
 * <h2>How it was found</h2>
 * Downstream, on {@code AudioFile.binding}: a single-valued containment holding the path a file lives at. Every
 * file one client imported reached every other client with no binding at all, and a fresh checkout agreed, because
 * the element had never been created. What a project was shared with survived — sharing sends a whole model rather
 * than a change — so the hole only showed up between two clients, which is the hardest place to look.
 *
 * <p>The negative controls are the other half of the claim: a cross-reference still creates nothing, and a move
 * into or out of a single-valued containment is still one {@link ReparentOperation} rather than a delete and a
 * create of the same child.
 */
class EmfContainmentCreatesWhatItLinksTest {

    private EClass node;
    private EReference parts;   // many-valued containment
    private EReference only;    // single-valued containment
    private EReference spare;   // a second single-valued containment, to move between
    private EReference seeAlso; // a cross-reference, not containment

    private XMIResource resource;
    private ProjectSpace ps;
    private EmfElementIds ids;

    @BeforeEach
    void setUp() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsURI("http://example.org/containment-creates");
        pkg.setNsPrefix("lib");
        node = f.createEClass();
        node.setName("Node");
        pkg.getEClassifiers().add(node);

        parts = reference(f, "parts", true, -1);
        only = reference(f, "only", true, 1);
        spare = reference(f, "spare", true, 1);
        seeAlso = reference(f, "seeAlso", false, 1);

        ResourceSet rs = new EmfModelMapper().newResourceSet(pkg);
        resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ids = new EmfElementIds(resource);
        ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);
    }

    private EReference reference(EcoreFactory f, String name, boolean containment, int upperBound) {
        EReference r = f.createEReference();
        r.setName(name);
        r.setEType(node);
        r.setContainment(containment);
        r.setUpperBound(upperBound);
        node.getEStructuralFeatures().add(r);
        return r;
    }

    @SuppressWarnings("unchecked")
    private static List<EObject> listOf(EObject owner, EReference reference) {
        return (List<EObject>) owner.eGet(reference);
    }

    private int mark() {
        return ps.pendingOperations().size();
    }

    private List<AbstractOperation> since(int from) {
        List<AbstractOperation> all = ps.pendingOperations();
        return List.copyOf(all.subList(from, all.size()));
    }

    /** The project a second client reaches by replaying everything recorded so far. */
    private InMemoryProject replayed() {
        InMemoryProject project = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(project);
        }
        return project;
    }

    /**
     * The same replay into a live EMF model, which is what a real client applies an incoming span to.
     *
     * <p>Both, and not one: they are different {@link Project} implementations with different failure modes, and
     * that difference is not hypothetical. {@link InMemoryProject} stores reference ids verbatim and does not care
     * what order elements arrive in; {@link EmfProject} resolves each id to a live {@code EObject} at the moment
     * it is written, so for it arrival order is everything — and it silently dropped a link to an element that
     * had not arrived yet. A subtree is added parent-first, so that was every containment edge inside one. An
     * assertion against the in-memory replica alone said the operations were right and proved nothing about the
     * model a second client ends up looking at.
     */
    private EmfProject replayedIntoEmf() {
        XMIResource target = (XMIResource) new EmfModelMapper().newResourceSet(node.getEPackage())
                .createResource(URI.createURI("replayed.xmi"));
        EmfProject project = new EmfProject(target, node.getEPackage());
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(project);
        }
        return project;
    }

    /** What {@code owner} holds in {@code feature} in the replayed EMF model, as ids. */
    private List<ModelElementId> emfLinks(EmfProject replayed, EObject owner, String feature) {
        return List.copyOf(replayed.element(ids.of(owner)).references(feature));
    }

    // ---- the single-valued hole --------------------------------------------------------------------------

    @Test
    void settingAChildIntoASingleValuedContainmentCreatesIt() {
        EObject parent = EcoreUtil.create(node);
        resource.getContents().add(parent);
        EObject child = EcoreUtil.create(node);
        int mark = mark();

        parent.eSet(only, child);

        List<AbstractOperation> ops = since(mark);
        assertEquals(2, ops.size(), "the create, then the link that names it: " + ops);
        assertFalse(assertInstanceOf(CreateDeleteOperation.class, ops.get(0)).isDelete());
        assertEquals(ids.of(child), ops.get(0).modelElementId());
        SingleReferenceOperation link = assertInstanceOf(SingleReferenceOperation.class, ops.get(1));
        assertEquals(ids.of(child), link.newValue(),
                "and the create comes first, because the link names the child by id");

        assertTrue(replayed().contains(ids.of(child)),
                "a second client replaying this commit has the child, not a link to nothing");
        assertEquals(List.of(ids.of(child)), emfLinks(replayedIntoEmf(), parent, "only"),
                "and the live EMF model it is looking at has the child attached, not parked as a root");
    }

    @Test
    void clearingASingleValuedContainmentDeletesWhatItHeld() {
        EObject parent = EcoreUtil.create(node);
        EObject child = EcoreUtil.create(node);
        resource.getContents().add(parent);
        parent.eSet(only, child);
        int mark = mark();

        parent.eSet(only, null);

        List<AbstractOperation> ops = since(mark);
        assertEquals(2, ops.size(), "the unlink, then the delete it released: " + ops);
        assertInstanceOf(SingleReferenceOperation.class, ops.get(0));
        assertTrue(assertInstanceOf(CreateDeleteOperation.class, ops.get(1)).isDelete(),
                "a child dropped out of the tree is gone, not an orphan nothing can reach");

        assertFalse(replayed().contains(ids.of(child)));
    }

    @Test
    void replacingTheChildCreatesTheNewOneAndDeletesTheOld() {
        EObject parent = EcoreUtil.create(node);
        EObject first = EcoreUtil.create(node);
        resource.getContents().add(parent);
        parent.eSet(only, first);
        EObject second = EcoreUtil.create(node);
        int mark = mark();

        parent.eSet(only, second);

        List<AbstractOperation> ops = since(mark);
        assertEquals(3, ops.size(), "create the new, move the link, delete the displaced: " + ops);
        assertFalse(assertInstanceOf(CreateDeleteOperation.class, ops.get(0)).isDelete());
        assertInstanceOf(SingleReferenceOperation.class, ops.get(1));
        assertTrue(assertInstanceOf(CreateDeleteOperation.class, ops.get(2)).isDelete());

        InMemoryProject replayed = replayed();
        assertTrue(replayed.contains(ids.of(second)));
        assertFalse(replayed.contains(ids.of(first)));
        assertEquals(List.of(ids.of(second)), replayed.element(ids.of(parent)).references("only"));
    }

    // ---- the subtree hole ---------------------------------------------------------------------------------

    @Test
    void attachingASubtreeCreatesTheWholeSubtree() {
        // The builder's shape: the children go in while the parent is still detached, so EMF fires no
        // notification for any of them — only for the attach at the end.
        EObject root = EcoreUtil.create(node);
        resource.getContents().add(root);
        EObject child = EcoreUtil.create(node);
        EObject inMany = EcoreUtil.create(node);
        EObject inSingle = EcoreUtil.create(node);
        EObject deeper = EcoreUtil.create(node);
        listOf(child, parts).add(inMany);
        child.eSet(only, inSingle);
        inSingle.eSet(only, deeper);
        int mark = mark();

        listOf(root, parts).add(child);

        List<AbstractOperation> ops = since(mark);
        assertEquals(2, ops.size(), "one create carrying the subtree, then the link: " + ops);
        assertEquals(4, assertInstanceOf(CreateDeleteOperation.class, ops.get(0)).elements().size(),
                "the child and everything it contains, however deep");

        InMemoryProject replayed = replayed();
        for (EObject element : List.of(root, child, inMany, inSingle, deeper)) {
            assertTrue(replayed.contains(ids.of(element)), "missing " + ids.of(element));
        }
        assertEquals(List.of(ids.of(deeper)), replayed.element(ids.of(inSingle)).references("only"),
                "the links inside the subtree were always recorded; it was the elements that were missing");

        // And the same subtree in a live EMF model, where a parent is added before the children it names.
        EmfProject emf = replayedIntoEmf();
        assertEquals(List.of(ids.of(child)), emfLinks(emf, root, "parts"));
        assertEquals(List.of(ids.of(inMany)), emfLinks(emf, child, "parts"));
        assertEquals(List.of(ids.of(inSingle)), emfLinks(emf, child, "only"));
        assertEquals(List.of(ids.of(deeper)), emfLinks(emf, inSingle, "only"),
                "however deep, and whichever shape of containment holds it");
    }

    @Test
    void attachingAWholeModelToTheResourceCreatesAllOfIt() {
        EObject root = EcoreUtil.create(node);
        EObject child = EcoreUtil.create(node);
        listOf(root, parts).add(child);
        int mark = mark();

        resource.getContents().add(root);

        List<AbstractOperation> ops = since(mark);
        assertEquals(1, ops.size(), ops.toString());
        assertEquals(2, assertInstanceOf(CreateDeleteOperation.class, ops.get(0)).elements().size());
        assertTrue(replayed().contains(ids.of(child)));
        assertEquals(List.of(ids.of(child)), emfLinks(replayedIntoEmf(), root, "parts"));
    }

    @Test
    void detachingASubtreeDeletesAllOfIt() {
        EObject parent = EcoreUtil.create(node);
        EObject child = EcoreUtil.create(node);
        EObject grandchild = EcoreUtil.create(node);
        resource.getContents().add(parent);
        listOf(parent, parts).add(child);
        listOf(child, parts).add(grandchild);
        int mark = mark();

        EcoreUtil.remove(child);

        List<AbstractOperation> ops = since(mark);
        assertEquals(2, ops.size(), ops.toString());
        CreateDeleteOperation delete = assertInstanceOf(CreateDeleteOperation.class, ops.get(1));
        assertTrue(delete.isDelete());
        assertEquals(2, delete.elements().size(), "the child and its own contents leave together");

        InMemoryProject replayed = replayed();
        assertFalse(replayed.contains(ids.of(child)));
        assertFalse(replayed.contains(ids.of(grandchild)), "or the grandchild outlives its parent");
    }

    // ---- the negative controls ----------------------------------------------------------------------------

    @Test
    void aCrossReferenceSetStillCreatesNothing() {
        EObject a = EcoreUtil.create(node);
        EObject b = EcoreUtil.create(node);
        resource.getContents().add(a);
        resource.getContents().add(b);
        int mark = mark();

        a.eSet(seeAlso, b);

        List<AbstractOperation> ops = since(mark);
        assertEquals(1, ops.size(), "pointing at something does not bring it into being: " + ops);
        assertInstanceOf(SingleReferenceOperation.class, ops.get(0));
    }

    @Test
    void aCrossReferenceUnsetStillDeletesNothing() {
        EObject a = EcoreUtil.create(node);
        EObject b = EcoreUtil.create(node);
        resource.getContents().add(a);
        resource.getContents().add(b);
        a.eSet(seeAlso, b);
        int mark = mark();

        a.eSet(seeAlso, null);

        List<AbstractOperation> ops = since(mark);
        assertEquals(1, ops.size(), ops.toString());
        assertTrue(replayed().contains(ids.of(b)), "b is still in the tree; only the link went");
    }

    @Test
    void movingAChildIntoASingleValuedContainmentIsStillOneReparent() {
        // The marker a reparent leaves is matched by the attach that completes it. A single-valued containment
        // attaches by SET rather than by ADD, so without that the move would be recorded as a move and then a
        // create of the child it had just moved.
        EObject oldParent = EcoreUtil.create(node);
        EObject newParent = EcoreUtil.create(node);
        EObject child = EcoreUtil.create(node);
        resource.getContents().add(oldParent);
        resource.getContents().add(newParent);
        listOf(oldParent, parts).add(child);
        int mark = mark();

        newParent.eSet(only, child);

        List<AbstractOperation> ops = since(mark);
        assertEquals(2, ops.size(), "the reparent, and the link that carries the new feature: " + ops);
        ReparentOperation move = assertInstanceOf(ReparentOperation.class, ops.get(0));
        assertEquals(ids.of(child), move.child());
        assertEquals("parts", move.oldFeature());
        assertEquals("only", move.newFeature());
        assertInstanceOf(SingleReferenceOperation.class, ops.get(1));
        for (AbstractOperation op : ops) {
            assertFalse(op instanceof CreateDeleteOperation,
                    "a move is not a destruction and a re-creation: " + ops);
        }

        ModelElementId childId = ids.of(child);
        InMemoryProject replayed = replayed();
        assertTrue(replayed.contains(childId), "the child survives the move");
        assertEquals(List.of(), replayed.element(ids.of(oldParent)).references("parts"));
        assertEquals(List.of(childId), replayed.element(ids.of(newParent)).references("only"));
        assertEquals(List.of(childId), emfLinks(replayedIntoEmf(), newParent, "only"));
    }

    @Test
    void movingAChildOutOfASingleValuedContainmentIsStillOneReparent() {
        EObject parent = EcoreUtil.create(node);
        EObject child = EcoreUtil.create(node);
        resource.getContents().add(parent);
        parent.eSet(only, child);
        int mark = mark();

        parent.eSet(spare, child); // out of one single-valued containment and into another

        List<AbstractOperation> ops = since(mark);
        for (AbstractOperation op : ops) {
            assertFalse(op instanceof CreateDeleteOperation,
                    "the child left 'only' for 'spare'; it did not stop existing on the way: " + ops);
        }
        ReparentOperation move = assertInstanceOf(ReparentOperation.class, ops.get(0));
        assertEquals("only", move.oldFeature());
        assertEquals("spare", move.newFeature());

        InMemoryProject replayed = replayed();
        assertTrue(replayed.contains(ids.of(child)));
        assertEquals(List.of(), replayed.element(ids.of(parent)).references("only"));
        assertEquals(List.of(ids.of(child)), replayed.element(ids.of(parent)).references("spare"));
    }
}
