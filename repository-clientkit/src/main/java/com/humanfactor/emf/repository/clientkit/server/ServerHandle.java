package com.humanfactor.emf.repository.clientkit.server;

import java.net.URI;

/**
 * A handle to a launched Local Vellum process (drill-down {@code vellum-rcp-local-server-and-acl.md}, Part A).
 * Abstracts <em>how</em> the server was started — an out-of-process child JVM in the shipped product (ADR 0001:
 * the server dist is a launch resource, never OSGi-linked), or an in-process {@code ServerLauncher.Node} in a
 * developer build — so the controller and its tests are independent of the launch mechanism.
 */
public interface ServerHandle {

    /** The base URI of the server's repository endpoint (host + port), used for readiness and connection. */
    URI baseUri();

    /** True while the underlying process is alive. */
    boolean isAlive();

    /** Stop the server and release its resources. Idempotent. */
    void stop();
}
