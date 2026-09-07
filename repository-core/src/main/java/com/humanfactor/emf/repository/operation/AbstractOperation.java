package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Root of the operation taxonomy (spec §4.2). An operation is a reversible
 * transformation of a {@link Project}.
 *
 * <p>Contracts (spec §4.2, §8):
 * <ul>
 *   <li><b>Application robustness</b> — {@link #apply(Project)} never throws; when it
 *       refers to elements or values that do not exist it is a no-op (zero effect).</li>
 *   <li><b>Reverse determinism</b> — {@code reverse().reverse()} equals the original.</li>
 *   <li><b>Cancellation</b> — applying {@code o} then {@code o.reverse()} restores the
 *       prior project state.</li>
 * </ul>
 */
public abstract class AbstractOperation implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Transforms the project as described by this operation (robust; may be a no-op). */
    public abstract void apply(Project project);

    /** The inverse operation. {@code reverse().reverse()} must equal this operation. */
    public abstract AbstractOperation reverse();

    /**
     * Returns a normalized, semantically-equivalent operation (spec §5.3). The default
     * is identity; composites override to flatten and drop inert sub-operations.
     */
    public AbstractOperation canonize() {
        return this;
    }

    /** The primary element this operation refers to (may be {@code null} for a composite). */
    public abstract ModelElementId modelElementId();

    /** Direct sub-operations (composites); primitives return an empty list. */
    public List<AbstractOperation> subOperations() {
        return List.of();
    }

    /**
     * All model elements this operation involves: its {@link #modelElementId() primary} element plus — for reference
     * operations — the elements it links to (the reference's other end), unioned recursively with those of any
     * sub-operations. Used to scope a project's history to a single element ("every commit that touched E";
     * drill-down {@code vellum-rcp-history-browser.md} §8). The default is the primary element (when set) together
     * with the sub-operations'; reference operations override to add their referenced ids. Insertion-ordered.
     */
    public Set<ModelElementId> involvedModelElements() {
        Set<ModelElementId> ids = new LinkedHashSet<>();
        ModelElementId primary = modelElementId();
        if (primary != null) {
            ids.add(primary);
        }
        for (AbstractOperation sub : subOperations()) {
            ids.addAll(sub.involvedModelElements());
        }
        return ids;
    }

    /**
     * Every place this operation writes, at feature granularity where it can name one (spec §4.2).
     *
     * <p>The finer companion of {@link #involvedModelElements()}, for consumers that must decide whether one
     * operation could have produced another — attribution of what a suspended change recorder discarded is the
     * motivating case, where "the same element" is too coarse an answer and reports a reaction as an echo.
     *
     * <p><b>This default names no feature at all</b>, and that is the safe direction rather than an omission: it
     * returns the {@linkplain FeatureTouch#wholeElement whole-element} wildcard for the primary element together
     * with the sub-operations' touches, so an operation type that has not overridden it stays exactly as permissive
     * as {@code involvedModelElements()} — it can never be the cause of a false accusation. Overriding narrows;
     * {@link FeatureOperation} does, because it knows the feature it writes. Insertion-ordered.
     *
     * <p>An override must include <em>everything</em> the operation writes, including the far side of a link, or a
     * consumer will conclude a write it did cause came from somewhere else. When the far side's feature is unknown
     * — it usually is, being the other end's business — the wildcard is the correct answer, not a guess.
     */
    public Set<FeatureTouch> involvedFeatures() {
        Set<FeatureTouch> touches = new LinkedHashSet<>();
        ModelElementId primary = modelElementId();
        if (primary != null) {
            touches.add(FeatureTouch.wholeElement(primary));
        }
        for (AbstractOperation sub : subOperations()) {
            touches.addAll(sub.involvedFeatures());
        }
        return touches;
    }
}
