package com.humanfactor.emf.repository.api.admin;

/**
 * A node's place in its lifecycle (production-readiness PROD-04): only {@code RUNNING} is ready to serve;
 * {@code DRAINING}/{@code DRAINED} are the two-phase drain states. Part of the client↔server contract — an
 * operator client reconstructs it from a readiness response — so it lives in {@code api.admin} rather than
 * nested in the server-side {@code NodeHealth} monitor that owns it.
 */
public enum NodeState {
    RUNNING, DRAINING, DRAINED
}
