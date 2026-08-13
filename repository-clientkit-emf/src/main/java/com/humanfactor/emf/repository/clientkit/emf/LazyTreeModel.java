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
 * To bound that, a node reveals at most {@link #DEFAULT_WINDOW} real children; if it has more, a synthetic
 * {@link MoreNode} takes the last slot. That {@code MoreNode} is itself a branch: expanding it reveals the next
 * window and, if children still remain, a deeper {@code MoreNode}. So the tail is a <em>chain of chunks</em>, each
 * holding at most one window — no node ever holds more than a page of children, and the per-item native cost stays
 * flat however deep the user pages. (Growing one node's window instead would rebuild an ever-larger flat list and
 * make each "show more" quadratic — the bug this replaces.)
 *
 * <p>Each real element's child list is snapshotted on first use and cached until {@link #invalidate invalidated}.
 * {@link MoreNode}s hold no state — they are computed on the fly from their owner's cached list — so revealing more
 * (or a model edit) needs no per-node bookkeeping. Containment only: cross-reference targets are not tree nodes
 * (they stay in the Properties view).
 */
public final class LazyTreeModel {

    /** Real children revealed per window step before a {@link MoreNode} chunk continues the list. */
    public static final int DEFAULT_WINDOW = 1_000;

    private final Object input;
    private final int windowStep;
    private final Map<Object, List<Object>> rawByElement = new IdentityHashMap<>();

    public LazyTreeModel(Object input) {
        this(input, DEFAULT_WINDOW);
    }

    public LazyTreeModel(Object input, int windowStep) {
        this.input = input;
        this.windowStep = Math.max(1, windowStep);
    }

    /** Children of {@code element}: up to one window of real children, plus a trailing {@link MoreNode} when more remain. */
    public int childCount(Object element) {
        int available = element instanceof MoreNode more ? available(more) : raw(element).size();
        return available > windowStep ? windowStep + 1 : available;
    }

    /** The child of {@code element} at {@code index} — a real child, a {@link MoreNode} chunk, or {@code null} if none. */
    public Object child(Object element, int index) {
        if (index < 0) {
            return null;
        }
        Object owner = element instanceof MoreNode more ? more.owner() : element;
        int base = element instanceof MoreNode more ? more.offset() : 0;
        List<Object> raw = raw(owner);
        int start = base + index;
        if (index < windowStep && start < raw.size()) {
            return raw.get(start);
        }
        // The trailing slot is a MoreNode continuing the list, but only when a real child sits beyond this window.
        int nextOffset = base + windowStep;
        return index == windowStep && raw.size() > nextOffset
                ? new MoreNode(owner, nextOffset, raw.size() - nextOffset)
                : null;
    }

    /**
     * Whether {@code element} has any children, without building or caching a child list where avoidable. A
     * {@link MoreNode} chunk is always a branch (it exists only when real children remain behind it); for a real
     * element this is bounded by the number of containment <em>features</em> (a metamodel constant), not the child
     * count, so it is cheap to call for every row scrolled into view.
     */
    public boolean hasChildren(Object element) {
        if (element instanceof MoreNode more) {
            return available(more) > 0;
        }
        if (element == input) {
            return input instanceof Resource resource && !resource.getContents().isEmpty();
        }
        return element instanceof EObject eo && !eo.eContents().isEmpty();
    }

    /**
     * The tree parent: a {@link MoreNode} chunk's parent is the node that shows it as its trailing child — its
     * owner for the first chunk, else the preceding chunk; an {@link EObject}'s is its container; else {@code null}.
     */
    public Object parent(Object element) {
        if (element instanceof MoreNode more) {
            int previousOffset = more.offset() - windowStep;
            if (previousOffset <= 0) {
                return more.owner(); // the first chunk hangs directly off the paged element
            }
            return new MoreNode(more.owner(), previousOffset, raw(more.owner()).size() - previousOffset);
        }
        return element instanceof EObject eo ? eo.eContainer() : null;
    }

    /** Drops the cached child list for {@code element}, so the next read reflects the model. */
    public void invalidate(Object element) {
        rawByElement.remove(element);
    }

    /** Real children of a {@link MoreNode}'s owner still hidden from its offset onward (recomputed, edit-safe). */
    private int available(MoreNode more) {
        return Math.max(0, raw(more.owner()).size() - more.offset());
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
