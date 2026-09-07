package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * Base for operations changing a reference feature (spec §4.2). Carries the
 * bidirectional flag and opposite-feature name so a concrete implementation can
 * maintain inverse references when required.
 */
public abstract class ReferenceOperation extends FeatureOperation {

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
    private static final long serialVersionUID = 8677707289132141516L;

    protected final boolean bidirectional;
    protected final String oppositeFeature;

    protected ReferenceOperation(ModelElementId elementId, String featureName,
                                 boolean bidirectional, String oppositeFeature) {
        super(elementId, featureName);
        this.bidirectional = bidirectional;
        this.oppositeFeature = oppositeFeature;
    }

    public boolean bidirectional() {
        return bidirectional;
    }

    public String oppositeFeature() {
        return oppositeFeature;
    }
}
