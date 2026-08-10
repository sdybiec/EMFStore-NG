/**
 * Local Vellum server control for the workbench (milestone M3, drill-down
 * {@code docs/design/vellum-rcp-local-server-and-acl.md}, Part A). {@link com.humanfactor.emf.repository.clientkit.server.LocalServerController}
 * drives a bundled server through STOPPED → STARTING → RUNNING → STOPPED via injectable seams
 * ({@link com.humanfactor.emf.repository.clientkit.server.LocalServerLauncher},
 * {@link com.humanfactor.emf.repository.clientkit.server.ReadinessProbe}, {@link com.humanfactor.emf.repository.clientkit.server.Sleeper}), so
 * this package has no dependency on {@code repository-server} and is fully headless-testable.
 */
package com.humanfactor.emf.repository.clientkit.server;
