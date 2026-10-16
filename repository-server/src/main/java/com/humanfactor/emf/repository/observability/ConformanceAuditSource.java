package com.humanfactor.emf.repository.observability;

/**
 * A read-only view of an off-thread conformance audit's progress, so {@link PerformanceMetrics} can export how
 * far behind the head a flagging server's validation is running (§14.1, ADR 0019 slice 5) without this package
 * depending on the validation one. {@code ConformanceAudit} implements it; a deployment wires it in with
 * {@code metrics.trackConformanceAudit(() -> service.conformanceAudit().orElse(null))}.
 *
 * <h2>Why a backlog is a metric and not an implementation detail</h2>
 * Moving the validation off the committing thread changes what silence means. Under the synchronous posture, no
 * finding for a version means that version was examined and was clean. Once the examination trails the commit,
 * it means <em>examined and clean, or not examined yet</em> — and those have the same shape in a report and in a
 * dashboard. The backlog is the only thing that tells them apart, which is why an async audit that exports
 * nothing is worse than a synchronous one.
 */
public interface ConformanceAuditSource {

    /** Versions accepted and not yet examined, across every project. */
    long backlog();

    /** Examinations finished, whether they found anything or not — the "somebody looked" counter. */
    long audits();

    /**
     * Times an examination had to run on the committing thread instead: the per-project queue was full, or the
     * executor refused the work. The cost is a slower commit rather than a lost finding, so a rising rate is a
     * sizing signal and not an error.
     */
    long backPressure();
}
