/**
 * The SWT-free foundation of the Vellum Workbench (drill-down {@code docs/design/vellum-rcp-scaffolding-and-shell.md}).
 *
 * <p>This package projects the client SDK's offline workspace layer
 * ({@code com.humanfactor.emf.repository.client.workspace}) into a UI-facing {@link com.vellum.workbench.core.WorkspaceModel}:
 * a registry of {@link com.vellum.workbench.core.ProjectNode}s with a lifecycle
 * {@link com.vellum.workbench.core.ProjectState} and {@link com.vellum.workbench.core.WorkspaceEvent} change
 * notifications. It holds no SWT or Eclipse UI dependency, so the whole layer is headless-unit-testable and the
 * workbench shell (advisors, Model Explorer) sits on top of it without owning workspace logic.
 */
package com.vellum.workbench.core;
