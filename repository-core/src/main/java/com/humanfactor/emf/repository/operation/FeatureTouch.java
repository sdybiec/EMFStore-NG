package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Objects;

/**
 * One place an operation writes: a feature of an element, or an element as a whole (spec §4.2).
 *
 * <p>The finer half of {@link AbstractOperation#involvedModelElements()}. That method answers "which elements does
 * this operation concern", which is the right question for scoping history to an element and too coarse for deciding
 * whether one operation could have produced another. This answers "which <em>features</em>", so an attribute set on
 * {@code title} and one on {@code name} of the same element are distinguishable.
 *
 * <h2>Why a whole-element touch exists, rather than making every touch precise</h2>
 * Some operations genuinely write an element wholesale and cannot name a feature: a {@link CreateDeleteOperation}
 * brings an element into existence with all of its attributes and references at once, and the far end of a reference
 * edit is re-parented or re-linked by the other side's write rather than by a feature this operation names. Claiming
 * a feature for those would be a fiction, and a precise-looking one that is wrong is worse than an honest wildcard.
 *
 * <p>So {@code feature == null} means <b>the whole element</b>, and {@link #covers(FeatureTouch)} is deliberately
 * asymmetric: a whole-element touch covers every touch on that element, while a precise touch covers only the
 * identical one. A consumer matching what was <em>expected</em> against what was <em>observed</em> must therefore ask
 * {@code expected.covers(observed)} and never the reverse — an expectation of "the whole element" subsumes an
 * observation of one feature, but an expectation of one feature does not subsume an observation of the whole element.
 *
 * @param element the element written; never null
 * @param feature the feature written, or null for the element as a whole
 */
public record FeatureTouch(ModelElementId element, String feature) {

    public FeatureTouch {
        Objects.requireNonNull(element, "element");
    }

    /** A write to one named feature of {@code element}. */
    public static FeatureTouch of(ModelElementId element, String feature) {
        return new FeatureTouch(element, Objects.requireNonNull(feature, "feature"));
    }

    /** A write to {@code element} as a whole — every feature of it, named or not. */
    public static FeatureTouch wholeElement(ModelElementId element) {
        return new FeatureTouch(element, null);
    }

    /** Whether this touch is the wildcard: the element as a whole rather than one of its features. */
    public boolean isWholeElement() {
        return feature == null;
    }

    /**
     * Whether a write described by this touch could have produced {@code observed}.
     *
     * <p>True when both name the same element and either this is the whole-element wildcard or the two name the
     * same feature. Read it as "this expectation accounts for that observation"; see the asymmetry note above.
     */
    public boolean covers(FeatureTouch observed) {
        return element.equals(observed.element) && (feature == null || feature.equals(observed.feature));
    }

    @Override
    public String toString() {
        return element + (feature == null ? "/*" : "/" + feature);
    }
}
