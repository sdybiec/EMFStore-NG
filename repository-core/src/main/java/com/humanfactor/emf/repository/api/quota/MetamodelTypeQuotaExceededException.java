package com.humanfactor.emf.repository.api.quota;

/**
 * Thrown when a commit would push a <em>metamodel type</em> past its {@link CommitQuota} budget
 * (spec §4.1, §13.2, §14.7) — a cap on how many operations may touch elements of a given
 * metamodel type (EClass), e.g. bounding churn on {@code Book} elements independently of
 * {@code Author} ones. Distinct from the per-operation-<em>type</em> quota (which keys by the kind
 * of change): this keys by the kind of <em>element</em> changed. Mapped to HTTP {@code 402} over the
 * transport (with an {@code X-Quota-Scope: metamodel-type} marker) and reconstructed client-side.
 */
public final class MetamodelTypeQuotaExceededException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public MetamodelTypeQuotaExceededException(String message) {
        super(message);
    }
}
