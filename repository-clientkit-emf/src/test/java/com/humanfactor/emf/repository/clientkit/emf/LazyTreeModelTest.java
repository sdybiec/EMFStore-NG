package com.humanfactor.emf.repository.clientkit.emf;

import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lazy tree model backing the reflective editor's virtualized tree: containment children, addressable by index,
 * counted without materializing anything, cached and invalidatable. These are the correctness guarantees the
 * SWT.VIRTUAL content provider relies on to render only the rows on screen — while the tree it drives mirrors the
 * model's containment exactly (no synthetic paging nodes).
 */
class LazyTreeModelTest {

    private EReference writers;
    private EObject library;
    private Resource resource;

    @Test
    void rootsAreTheResourceContents() {
        build(3);
        LazyTreeModel model = new LazyTreeModel(resource);
        assertEquals(1, model.childCount(resource));
        assertSame(library, model.child(resource, 0));
        assertNull(model.parent(resource), "the input has no parent");
        assertNull(model.parent(library), "a resource root has no tree parent");
    }

    @Test
    void childrenAreContainmentChildrenAddressableByIndex() {
        build(5);
        LazyTreeModel model = new LazyTreeModel(resource);
        List<?> ws = (List<?>) library.eGet(writers);
        assertEquals(5, model.childCount(library));
        for (int i = 0; i < 5; i++) {
            assertSame(ws.get(i), model.child(library, i), "child " + i + " is the containment element itself");
            assertSame(library, model.parent(model.child(library, i)), "its parent is the container");
        }
        assertNull(model.child(library, 5), "out-of-range index is null, not an exception");
    }

    @Test
    void aLeafHasNoChildren() {
        build(1);
        LazyTreeModel model = new LazyTreeModel(resource);
        Object writer = model.child(library, 0);
        assertEquals(0, model.childCount(writer));
    }

    @Test
    void hasChildrenIsAnswerableWithoutCountingOrCaching() {
        build(3);
        LazyTreeModel model = new LazyTreeModel(resource);
        assertTrue(model.hasChildren(resource), "the resource has a root");
        assertTrue(model.hasChildren(library), "the library has writers");
        assertFalse(model.hasChildren(model.child(library, 0)), "a writer is a leaf");
    }

    @Test
    void aHugeChildListRevealsAWindowThenAFlatShowMoreLeaf() {
        // A container with far more children than the window shows the first window as real, direct children — at
        // their natural indices — and caps the branch with a single flat ShowMore leaf sibling in the last slot. The
        // ShowMore is not a nested branch: it has no children, and its tree parent is the container itself.
        int total = 50;
        int window = 10;
        build(total);
        LazyTreeModel model = new LazyTreeModel(resource, window);
        List<?> ws = (List<?>) library.eGet(writers);

        assertEquals(window + 1, model.childCount(library), "one window of real children plus the ShowMore slot");
        for (int i = 0; i < window; i++) {
            assertSame(ws.get(i), model.child(library, i), "revealed child " + i + " is the real element");
            assertSame(library, model.parent(model.child(library, i)), "a revealed child is a direct child");
        }
        Object more = model.child(library, window);
        assertEquals(ShowMore.class, more.getClass(), "the trailing slot is a ShowMore");
        assertEquals(total - window, ((ShowMore) more).remaining(), "it counts the still-hidden children");
        assertNull(model.child(library, window + 1), "nothing past the ShowMore");
        assertFalse(model.hasChildren(more), "the ShowMore is a leaf — activating it reveals more, it does not expand");
        assertEquals(0, model.childCount(more), "a leaf has no children");
        assertSame(library, model.parent(more), "the ShowMore's tree parent is the container it continues");
    }

    @Test
    void revealMoreExtendsTheSameContainerInPlaceUntilEverythingIsAFlatChild() {
        int total = 25;
        int window = 10;
        build(total);
        LazyTreeModel model = new LazyTreeModel(resource, window);
        List<?> ws = (List<?>) library.eGet(writers);

        // First reveal: window real children + ShowMore(15).
        assertEquals(window + 1, model.childCount(library));
        assertEquals(total - window, ((ShowMore) model.child(library, window)).remaining());

        // Reveal another window: now 20 real children + ShowMore(5) — the newly shown ones are direct children.
        assertEquals(2 * window + 1, model.revealMore(library), "the container's new child count after revealing more");
        for (int i = 0; i < 2 * window; i++) {
            assertSame(ws.get(i), model.child(library, i), "child " + i + " is still a real, direct child (flat)");
            assertSame(library, model.parent(ws.get(i)), "no nesting — every revealed child's parent is the container");
        }
        assertEquals(total - 2 * window, ((ShowMore) model.child(library, 2 * window)).remaining());

        // Reveal the rest: the window would overshoot, so it clamps to total and the ShowMore disappears.
        assertEquals(total, model.revealMore(library), "fully revealed: exactly the real child count, no ShowMore");
        assertSame(ws.get(total - 1), model.child(library, total - 1), "last real child at the final index");
        assertNull(model.child(library, total), "nothing past the last real child once fully revealed");
        for (Object child : ws) {
            assertSame(library, model.parent(child), "every child is a direct child of the container");
        }
    }

    @Test
    void invalidateReflectsAModelMutation() {
        build(2);
        LazyTreeModel model = new LazyTreeModel(resource);
        assertEquals(2, model.childCount(library));

        @SuppressWarnings("unchecked")
        List<EObject> ws = (List<EObject>) library.eGet(writers);
        ws.add(EcoreUtil.create((EClass) writers.getEType()));

        assertEquals(2, model.childCount(library), "the cached count is stable until invalidated");
        model.invalidate(library);
        assertEquals(3, model.childCount(library), "after invalidation the new child is counted");
    }

    // ---- fixture ---------------------------------------------------------------

    private void build(int writerCount) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EClass writer = f.createEClass();
        writer.setName("Writer");
        EClass libraryClass = f.createEClass();
        libraryClass.setName("Library");
        writers = f.createEReference();
        writers.setName("writers");
        writers.setContainment(true);
        writers.setUpperBound(-1);
        writers.setEType(writer);
        libraryClass.getEStructuralFeatures().add(writers);
        EPackage pkg = f.createEPackage();
        pkg.setName("lib");
        pkg.setNsPrefix("lib");
        pkg.setNsURI("http://example.com/lib/1.0.0");
        pkg.getEClassifiers().add(writer);
        pkg.getEClassifiers().add(libraryClass);

        ResourceSet rs = new EmfModelMapper().newResourceSet(pkg);
        resource = rs.createResource(URI.createURI("m.xmi"));
        library = EcoreUtil.create(libraryClass);
        @SuppressWarnings("unchecked")
        List<EObject> list = (List<EObject>) library.eGet(writers);
        for (int i = 0; i < writerCount; i++) {
            list.add(EcoreUtil.create(writer));
        }
        resource.getContents().add(library);
    }
}
