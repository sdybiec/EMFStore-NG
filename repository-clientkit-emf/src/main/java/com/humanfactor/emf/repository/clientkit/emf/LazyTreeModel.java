package com.humanfactor.emf.repository.clientkit.emf;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;

/**
 * A lazy, <em>windowed</em>, containment-based tree model over an EMF {@link Resource}, for driving a virtualized
 * (SWT.VIRTUAL) tree. An element's children are its containment children — a {@code Resource}'s are its root
 * objects, an {@code EObject}'s are its {@code eContents()} — addressable by index and counted without
 * materializing item-provider wrappers.
 *
 * <p><b>Windowing.</b> The native tree does work proportional to a node's <em>sibling</em> count on every item
 * update, so a node with tens of thousands of children makes scrolling crawl even when only a screenful is painted.
 * To bound that, a node reveals at most {@link #DEFAULT_WINDOW} real children at a time; if it has more, a synthetic
 * {@link MoreNode} appears as the last child, and {@link #showMore} reveals the next window. So no node ever holds
 * more than a page of children, and the per-item native cost stays flat.
 *
 * <p>Each element's child list is snapshotted on first use and cached until {@link #invalidate invalidated}; the
 * per-element window is remembered separately, so revealing more (or a model edit) does not reset how far the user
 * has paged. Containment only: cross-reference targets are not tree nodes (they stay in the Properties view).
 */
public final class LazyTreeModel {

    /** Real children revealed per window step before a {@link MoreNode} appears. */
    public static final int DEFAULT_WINDOW = 1_000;

    private final Object input;
    private final int windowStep;
    private final Map<Object, List<Object>> rawByElement = new IdentityHashMap<>();
    private final Map<Object, Integer> windowByElement = new IdentityHashMap<>();

    public LazyTreeModel(Object input) {
        this(input, DEFAULT_WINDOW);
    }

    public LazyTreeModel(Object input, int windowStep) {
        this.input = input;
        this.windowStep = Math.max(1, windowStep);
    }

    /** Children of {@code element}, capped at the current window plus a trailing {@link MoreNode} when more remain. */
    public int childCount(Object element) {
        if (element instanceof MoreNode) {
            return 0;
        }
        int raw = raw(element).size();
        int shown = Math.min(raw, window(element));
        return raw > shown ? shown + 1 : shown; // +1 for the "show more" node
    }

    /** The child of {@code element} at {@code index} — a real child, a {@link MoreNode}, or {@code null} if none. */
    public Object child(Object element, int index) {
        if (element instanceof MoreNode || index < 0) {
            return null;
        }
        List<Object> raw = raw(element);
        int shown = Math.min(raw.size(), window(element));
        if (index < shown) {
            return raw.get(index);
        }
        return index == shown && raw.size() > shown ? new MoreNode(element, raw.size() - shown) : null;
    }

    /**
     * Whether {@code element} has any children, without building or caching its child list. Bounded by the number of
     * containment <em>features</em> (a metamodel constant), not the child count, so it is cheap to call for every row
     * scrolled into view. A {@link MoreNode} is a leaf.
     */
    public boolean hasChildren(Object element) {
        if (element instanceof MoreNode) {
            return false;
        }
        if (element == input) {
            return input instanceof Resource resource && !resource.getContents().isEmpty();
        }
        return element instanceof EObject eo && !eo.eContents().isEmpty();
    }

    /** The tree parent: a {@link MoreNode}'s owner, an {@link EObject}'s container, else {@code null}. */
    public Object parent(Object element) {
        if (element instanceof MoreNode more) {
            return more.parent();
        }
        return element instanceof EObject eo ? eo.eContainer() : null;
    }

    /** Reveals the next window of {@code element}'s children; returns {@code false} if all are already shown. */
    public boolean showMore(Object element) {
        int raw = raw(element).size();
        int current = window(element);
        if (current >= raw) {
            return false;
        }
        windowByElement.put(element, current + windowStep);
        return true;
    }

    /** Drops the cached child list for {@code element} (its window is kept), so the next read reflects the model. */
    public void invalidate(Object element) {
        rawByElement.remove(element);
    }

    private int window(Object element) {
        Integer w = windowByElement.get(element);
        return w == null ? windowStep : w;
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
