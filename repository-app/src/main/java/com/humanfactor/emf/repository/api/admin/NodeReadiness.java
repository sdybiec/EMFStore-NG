package com.humanfactor.emf.repository.api.admin;

import java.util.List;

/**
 * A node's overall readiness, its lifecycle {@link NodeState}, and each probe's {@link ProbeResult} — the
 * {@code /readyz} body (production-readiness PROD-04). Part of the client↔server contract, reconstructed by an
 * operator client, so it lives in {@code api.admin} rather than nested in the server-side {@code NodeHealth}.
 */
public record NodeReadiness(boolean ready, NodeState state, List<ProbeResult> checks) {
}
