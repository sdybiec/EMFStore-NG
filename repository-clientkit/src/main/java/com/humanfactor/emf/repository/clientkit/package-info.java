/**
 * The SWT-free foundation of the Vellum Workbench (drill-down {@code docs/design/vellum-rcp-scaffolding-and-shell.md}).
 *
 * <p>This package projects the client SDK's offline workspace layer
 * ({@code com.humanfactor.emf.repository.client.workspace}) into a UI-facing {@link com.humanfactor.emf.repository.clientkit.WorkspaceView}:
 * a registry of {@link com.humanfactor.emf.repository.clientkit.ProjectSpaceView}s with a lifecycle
 * {@link com.humanfactor.emf.repository.clientkit.ProjectState} and {@link com.humanfactor.emf.repository.clientkit.WorkspaceEvent} change
 * notifications. It holds no SWT or Eclipse UI dependency, so the whole layer is headless-unit-testable and the
 * workbench shell (advisors, Model Explorer) sits on top of it without owning workspace logic.
 */
package com.humanfactor.emf.repository.clientkit;
