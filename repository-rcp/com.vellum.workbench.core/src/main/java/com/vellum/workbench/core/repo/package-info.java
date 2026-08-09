/**
 * Server-connection and repository-catalog view-models for the workbench (milestone M4, drill-down
 * {@code docs/design/vellum-rcp-share-checkout.md}). {@link com.vellum.workbench.core.repo.ServerConnection}
 * holds a server plus its in-memory session; {@link com.vellum.workbench.core.repo.ModelRepositoriesModel} lists
 * a server's projects through the {@link com.vellum.workbench.core.repo.RepositoryGateway} seam and
 * cross-references locally checked-out projects. SWT-free and headless-testable; the gateway's production binding
 * wraps {@code RepositoryHttpClient} plus the two additive server APIs (listProjects, deleteProject) the
 * drill-down flags.
 */
package com.vellum.workbench.core.repo;
