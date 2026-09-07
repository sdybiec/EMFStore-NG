package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.Objects;

/**
 * An operation on a named feature (attribute or reference) of a single element
 * (spec §4.2).
 */
public abstract class FeatureOperation extends AbstractOperation {

    /**
     * Pinned to the value the JVM computed for this class before it declared one, so every operation already
     * persisted keeps decoding.
     *
     * <p>Not a formality. This class had no {@code serialVersionUID}, so its identity on the wire was a hash of its
     * own member signatures — and adding a single method silently changed it, which broke the golden-blob decode
     * that exists to catch exactly this. Every {@link AbstractOperation} is {@link java.io.Serializable} and reaches
     * durable storage through version snapshots and the pending log, so the class was one harmless-looking edit away
     * from making stored history unreadable, with nothing in the source to warn anyone.
     */
    private static final long serialVersionUID = 329946653432416682L;

    protected final ModelElementId elementId;
    protected final String featureName;

    protected FeatureOperation(ModelElementId elementId, String featureName) {
        this.elementId = Objects.requireNonNull(elementId, "elementId");
        this.featureName = Objects.requireNonNull(featureName, "featureName");
    }

    public String featureName() {
        return featureName;
    }

    @Override
    public ModelElementId modelElementId() {
        return elementId;
    }

    /**
     * This operation writes exactly one named feature of one element, so it says so.
     *
     * <p>The narrowing that makes {@link AbstractOperation#involvedFeatures()} worth having: with the base class's
     * whole-element wildcard, a write to {@code title} and a write to {@code name} of the same element are the same
     * answer, and a consumer reconciling one against the other cannot tell them apart.
     *
     * <p>Reference subclasses widen this again for their far end — the element on the other side of the link is
     * written by that side's own feature, which this operation does not name — so they add a wildcard for it rather
     * than leaving the write unaccounted for.
     */
    @Override
    public java.util.Set<FeatureTouch> involvedFeatures() {
        java.util.Set<FeatureTouch> touches = new java.util.LinkedHashSet<>();
        touches.add(FeatureTouch.of(elementId, featureName));
        for (AbstractOperation sub : subOperations()) {
            touches.addAll(sub.involvedFeatures());
        }
        return touches;
    }
}
