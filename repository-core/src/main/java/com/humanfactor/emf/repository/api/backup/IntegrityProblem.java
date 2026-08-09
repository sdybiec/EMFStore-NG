package com.humanfactor.emf.repository.api.backup;

/**
 * One integrity failure found by a store / backup-archive scan: which project, and what is wrong (PROD-05).
 * Part of the client↔server contract — an operator client reconstructs it from a verify response — so it lives
 * in {@code api.backup} rather than nested in the server-side {@code IntegrityVerifier} that produces it.
 */
public record IntegrityProblem(String projectId, String detail) {
}
