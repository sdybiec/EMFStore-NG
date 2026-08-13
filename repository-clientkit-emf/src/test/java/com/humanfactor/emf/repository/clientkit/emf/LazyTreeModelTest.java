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
 * SWT.VIRTUAL content provider relies on to render only the rows on screen.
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
    void largeChildListIsWindowedWithAMoreNode() {
        build(10);
        LazyTreeModel model = new LazyTreeModel(resource, 4); // reveal 4 at a time

        assertEquals(5, model.childCount(library), "4 shown + 1 'more' node");
        for (int i = 0; i < 4; i++) {
            assertTrue(model.child(library, i) instanceof EObject, "first window is real children");
        }
        Object more = model.child(library, 4);
        assertTrue(more instanceof MoreNode, "the 5th slot is the 'show more' node");
        assertEquals(6, ((MoreNode) more).remaining(), "6 of 10 still hidden");
        assertFalse(model.hasChildren(more), "the 'more' node is a leaf");
        assertSame(library, model.parent(more), "its parent is the windowed node");
    }

    @Test
    void showMoreRevealsTheNextWindow() {
        build(10);
        LazyTreeModel model = new LazyTreeModel(resource, 4);
        assertEquals(5, model.childCount(library));

        assertTrue(model.showMore(library));
        assertEquals(9, model.childCount(library), "8 shown + 1 'more' node");

        assertTrue(model.showMore(library));
        assertEquals(10, model.childCount(library), "all 10 shown, no 'more' node");
        assertFalse(model.showMore(library), "nothing left to reveal");
    }

    @Test
    void aChildListWithinTheWindowHasNoMoreNode() {
        build(3);
        LazyTreeModel model = new LazyTreeModel(resource, 4);
        assertEquals(3, model.childCount(library), "no 'more' node when everything fits");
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
