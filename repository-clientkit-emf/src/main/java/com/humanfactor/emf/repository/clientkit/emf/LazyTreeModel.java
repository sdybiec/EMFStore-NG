package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * A lazy, containment-based tree model over an EMF {@link Resource}, for driving a virtualized ({@code SWT.VIRTUAL})
 * tree. An element's children are its containment children — a {@code Resource}'s are its root objects, an
 * {@code EObject}'s are its {@code eContents()} — addressable by index and counted without materializing
 * item-provider wrappers.
 *
 * <p><b>The rendered tree mirrors the model's containment exactly.</b> Every child of an element is a direct child at
 * its natural index; there are no synthetic paging ("N more…") nodes, so a container with tens of thousands of
 * children shows them as that many direct siblings — the structure the model actually has. The {@code SWT.VIRTUAL}
 * content provider materializes only the rows currently on screen, so a huge branch is still cheap to scroll; it is
 * the caller's virtualized viewer, not this model, that bounds what is realized.
 *
 * <p>Each element's child list is snapshotted on first use and cached until {@link #invalidate invalidated}, so
 * {@link #childCount} and {@link #child} are O(1) after the first touch. Containment only: cross-reference targets are
 * not tree nodes (they stay in the Properties view).
 */
public final class LazyTreeModel {

    private final Object input;
    private final Map<Object, List<Object>> rawByElement = new IdentityHashMap<>();

    public LazyTreeModel(Object input) {
        this.input = input;
    }

    /** The number of containment children of {@code element} — the real count, matching the model. */
    public int childCount(Object element) {
        return raw(element).size();
    }

    /** The containment child of {@code element} at {@code index}, or {@code null} for an out-of-range index. */
    public Object child(Object element, int index) {
        List<Object> raw = raw(element);
        return index >= 0 && index < raw.size() ? raw.get(index) : null;
    }

    /**
     * Whether {@code element} has any children, without building or caching a child list. For a real element this is
     * bounded by the number of containment <em>features</em> (a metamodel constant), not the child count, so it is
     * cheap to call for every row scrolled into view.
     */
    public boolean hasChildren(Object element) {
        if (element == input) {
            return input instanceof Resource resource && !resource.getContents().isEmpty();
        }
        return element instanceof EObject eo && !eo.eContents().isEmpty();
    }

    /** The tree parent: an {@link EObject}'s container; {@code null} for the input and for a resource root. */
    public Object parent(Object element) {
        return element instanceof EObject eo ? eo.eContainer() : null;
    }

    /** Drops the cached child list for {@code element}, so the next read reflects the model. */
    public void invalidate(Object element) {
        rawByElement.remove(element);
    }

    private List<Object> raw(Object element) {
        List<Object> cached = rawByElement.get(element);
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
        rawByElement.put(element, computed);
        return computed;
    }
}
