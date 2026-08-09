/**
 * Local Vellum server control for the workbench (milestone M3, drill-down
 * {@code docs/design/vellum-rcp-local-server-and-acl.md}, Part A). {@link com.vellum.workbench.core.server.LocalServerController}
 * drives a bundled server through STOPPED → STARTING → RUNNING → STOPPED via injectable seams
 * ({@link com.vellum.workbench.core.server.LocalServerLauncher},
 * {@link com.vellum.workbench.core.server.ReadinessProbe}, {@link com.vellum.workbench.core.server.Sleeper}), so
 * this package has no dependency on {@code repository-server} and is fully headless-testable.
 */
package com.vellum.workbench.core.server;
