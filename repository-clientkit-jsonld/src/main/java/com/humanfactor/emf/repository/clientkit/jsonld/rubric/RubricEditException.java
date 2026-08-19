package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.validate.Violation;

/**
 * Thrown by {@link RubricEditor} when an edit would violate the Rubric — the fail-fast half of ADR 0013's edit-time
 * guards. The offending edit never reaches the model (it is rejected before being applied/recorded), so the author
 * learns immediately rather than at commit or merge. The {@link #violation()} says what and where.
 */
public final class RubricEditException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final transient Violation violation;

    RubricEditException(Violation violation) {
        super(violation.toString());
        this.violation = violation;
    }

    /** The conformance violation this edit would have introduced. */
    public Violation violation() {
        return violation;
    }
}
