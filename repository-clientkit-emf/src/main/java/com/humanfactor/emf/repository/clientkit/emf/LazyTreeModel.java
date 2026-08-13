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
 * <p><b>Flat, model-shaped rendering with a bounded reveal.</b> Revealed children are the element's <em>real</em>
 * children, at their natural indices — the tree mirrors the model's containment, with no nesting. To keep a container
 * with tens of thousands of children from realizing them all at once (an SWT {@code Tree}, unlike a {@code Table},
 * allocates an item per child), a container reveals at most a {@linkplain #DEFAULT_WINDOW window} of children and puts
 * a single {@link ShowMore} <em>leaf sibling</em> in the last slot. Activating it ({@link #revealMore}) extends the
 * <em>same</em> container's window by another step — the newly revealed children are still direct children of the
 * container (flat), and the {@code ShowMore} moves to the new end until nothing remains. So paging never changes the
 * structure; it only bounds how much of a huge sibling list is materialized at a time.
 *
 * <p>Each element's child list is snapshotted on first use and cached until {@link #invalidate invalidated}, so
 * {@link #childCount} and {@link #child} are O(1) after the first touch. Containment only: cross-reference targets are
 * not tree nodes (they stay in the Properties view).
 */
public final class LazyTreeModel {

    /** Real children revealed per {@link #revealMore} step before a trailing {@link ShowMore} continues the list. */
    public static final int DEFAULT_WINDOW = 1_000;

    private final Object input;
    private final int windowStep;
    private final Map<Object, List<Object>> rawByElement = new IdentityHashMap<>();
    private final Map<Object, Integer> revealedByElement = new IdentityHashMap<>();

    public LazyTreeModel(Object input) {
        this(input, DEFAULT_WINDOW);
    }

    public LazyTreeModel(Object input, int windowStep) {
        this.input = input;
        this.windowStep = Math.max(1, windowStep);
    }

    /** Children of {@code element}: its revealed real children, plus a trailing {@link ShowMore} when more remain. */
    public int childCount(Object element) {
        if (element instanceof ShowMore) {
            return 0; // a leaf — activating it reveals more of its container, it does not expand
        }
        int total = raw(element).size();
        int revealed = revealed(element, total);
        return revealed < total ? revealed + 1 : revealed;
    }

    /** The child at {@code index}: a real containment child, the trailing {@link ShowMore}, or {@code null}. */
    public Object child(Object element, int index) {
        if (element instanceof ShowMore || index < 0) {
            return null;
        }
        List<Object> raw = raw(element);
        int total = raw.size();
        int revealed = revealed(element, total);
        if (index < revealed) {
            return raw.get(index);
        }
        return index == revealed && revealed < total ? new ShowMore(element, total - revealed) : null;
    }

    /**
     * Whether {@code element} has any children, without building or caching a child list. A {@link ShowMore} is a
     * leaf; otherwise this is bounded by the number of containment <em>features</em> (a metamodel constant), not the
     * child count, so it is cheap to call for every row scrolled into view.
     */
    public boolean hasChildren(Object element) {
        if (element instanceof ShowMore) {
            return false;
        }
        if (element == input) {
            return input instanceof Resource resource && !resource.getContents().isEmpty();
        }
        return element instanceof EObject eo && !eo.eContents().isEmpty();
    }

    /** The tree parent: a {@link ShowMore}'s container; an {@link EObject}'s container; else {@code null}. */
    public Object parent(Object element) {
        if (element instanceof ShowMore more) {
            return more.container();
        }
        return element instanceof EObject eo ? eo.eContainer() : null;
    }

    /**
     * Reveal the next window of {@code container}'s children in place (flat — the newly shown children are direct
     * children of {@code container}, not a nested branch). Returns the container's new child count, which the viewer
     * uses to resize the node; the {@link ShowMore} slot disappears once everything is revealed.
     */
    public int revealMore(Object container) {
        int total = raw(container).size();
        int revealed = revealed(container, total);
        revealedByElement.put(container, Math.min(revealed + windowStep, total));
        return childCount(container);
    }

    /** Drops the cached child list for {@code element}, so the next read reflects the model. Keeps its reveal window. */
    public void invalidate(Object element) {
        rawByElement.remove(element);
    }

    /** How many real children of {@code element} are currently revealed — one window until {@link #revealMore}. */
    private int revealed(Object element, int total) {
        return Math.min(revealedByElement.getOrDefault(element, windowStep), total);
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
