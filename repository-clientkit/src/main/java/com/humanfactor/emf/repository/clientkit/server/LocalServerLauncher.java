package com.humanfactor.emf.repository.clientkit.server;

/**
 * Starts a Local Vellum server and returns a {@link ServerHandle} (drill-down
 * {@code vellum-rcp-local-server-and-acl.md}, Part A). The seam that keeps {@code com.humanfactor.emf.repository.clientkit} free
 * of any dependency on {@code repository-server}: the production binding (a child-JVM launcher over the bundled
 * server dist, or {@code ServerLauncher.launch} in a dev build) lives in the product layer, while tests supply a
 * fake. A launch failure is reported by throwing {@link LocalServerException}.
 */
@FunctionalInterface
public interface LocalServerLauncher {

    ServerHandle launch(LocalServerConfig config);
}
