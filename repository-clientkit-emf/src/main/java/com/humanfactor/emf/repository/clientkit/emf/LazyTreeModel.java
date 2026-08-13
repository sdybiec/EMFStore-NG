package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * A lazy, containment-based tree model over an EMF {@link Resource}, for driving a virtualized (SWT.VIRTUAL) tree.
 * An element's children are its containment children — a {@code Resource}'s are its root objects, an
 * {@code EObject}'s are its {@code eContents()} — so a node's children can be counted and addressed by index
 * <em>without</em> materializing an item-provider wrapper (or a tree widget) for each one. Each element's child
 * list is snapshotted on first use and cached until {@link #invalidate invalidated}, so indexed access is O(1) and
 * stable across the many probes a virtual viewer makes while scrolling.
 *
 * <p>Containment only: cross-reference targets are not tree nodes (they stay in the Properties view). That is what
 * lets a huge branch — a Library with tens of thousands of writers — expand by building rows only for the visible
 * window rather than for every descendant. No EMF.Edit or SWT dependency, so it is unit-testable headlessly.
 */
public final class LazyTreeModel {

    private final Object input;
    private final Map<Object, List<Object>> childrenByElement = new IdentityHashMap<>();

    public LazyTreeModel(Object input) {
        this.input = input;
    }

    /** The number of children of {@code element} ({@code element} may be the input resource or any {@link EObject}). */
    public int childCount(Object element) {
        return childrenOf(element).size();
    }

    /** The child of {@code element} at {@code index}, or {@code null} if the index is out of range. */
    public Object child(Object element, int index) {
        List<Object> children = childrenOf(element);
        return index >= 0 && index < children.size() ? children.get(index) : null;
    }

    /**
     * Whether {@code element} has any children, without building or caching its child list. Bounded by the number of
     * containment <em>features</em> (a metamodel constant), not the child count, so it is cheap to call for every row
     * scrolled into view — unlike {@link #childCount}, which snapshots the whole list and is meant for a node the
     * viewer is actually expanding.
     */
    public boolean hasChildren(Object element) {
        if (element == input) {
            return input instanceof Resource resource && !resource.getContents().isEmpty();
        }
        return element instanceof EObject eo && !eo.eContents().isEmpty();
    }

    /** The tree parent: an {@link EObject}'s container, or {@code null} for a resource root or the input itself. */
    public Object parent(Object element) {
        return element instanceof EObject eo ? eo.eContainer() : null;
    }

    /** Drops the cached child list for {@code element}, so its next count/index reflects the current model. */
    public void invalidate(Object element) {
        childrenByElement.remove(element);
    }

    private List<Object> childrenOf(Object element) {
        List<Object> cached = childrenByElement.get(element);
        if (cached != null) {
            return cached;
        }
        List<Object> computed;
        if (element == input && input instanceof Resource resource) {
            computed = new ArrayList<>(resource.getContents());
        } else if (element instanceof EObject eo) {
            computed = new ArrayList<>(eo.eContents());
        } else {
            computed = List.of();
        }
        childrenByElement.put(element, computed);
        return computed;
    }
}
