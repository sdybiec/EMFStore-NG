package com.humanfactor.emf.repository.drift;

/**
 * Thrown when a local replica has diverged from the server's state for the version both claim to be at, and the
 * installed {@link DriftPolicy} chose {@link DriftAction#REFUSE} — or when it chose {@link DriftAction#REPAIR}
 * and the repair could not be performed.
 *
 * <p>Carries the {@link DriftReport}, so a caller that catches this has the element-level differences in hand
 * rather than having to reproduce the state that produced them. The message is the report's full detail for the
 * same reason: by the time anyone reads a stack trace, the two projects that disagreed are usually gone.
 */
public final class DriftDetectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient DriftReport report;

    public DriftDetectedException(DriftReport report) {
        super(report.detail());
        this.report = report;
    }

    public DriftDetectedException(String message, DriftReport report) {
        super(message + "\n" + report.detail());
        this.report = report;
    }

    /** What was found. Null only on a deserialized instance, which carries the message and not the structure. */
    public DriftReport report() {
        return report;
    }
}
