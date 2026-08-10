package com.humanfactor.emf.repository.clientkit.server;

/**
 * Lifecycle of the bundled Local Vellum server (drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A).
 *
 * <pre>
 *   STOPPED ──start()──▶ STARTING ──ready──▶ RUNNING ──stop()──▶ STOPPING ──▶ STOPPED
 *                           │                                                   ▲
 *                           └── launch fails / readiness times out ──▶ FAILED ──┘ (stop())
 * </pre>
 */
public enum ServerState {

    STOPPED,
    STARTING,
    RUNNING,
    STOPPING,
    FAILED;

    /** True while the controller holds a launched process (STARTING or RUNNING). */
    public boolean isActive() {
        return this == STARTING || this == RUNNING;
    }
}
