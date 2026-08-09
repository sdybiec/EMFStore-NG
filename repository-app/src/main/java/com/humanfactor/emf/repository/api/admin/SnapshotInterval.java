package com.humanfactor.emf.repository.api.admin;

/**
 * The snapshot interval for a project (production-readiness PROD): the effective value, the override (or
 * {@code null}), and the default. An admin-surface DTO — reconstructed by the operator client — so it lives in
 * {@code api.admin} rather than nested in the server-side {@code AdminControlApi}.
 */
public record SnapshotInterval(String project, int effective, Integer override, int defaultInterval) {
}
