/**
 * <b>The Vellum client SDK — the SPI / power layer beneath the workspace façade</b> (golden-paths design note
 * §Option&nbsp;6). These are the load-bearing seams: {@link com.humanfactor.emf.repository.client.ProjectSpace} (the
 * single-writer working copy with its durable pending log),
 * {@link com.humanfactor.emf.repository.client.SynchronizationController} (commit / update / sync against a
 * {@code RepositoryEndpoint}), the change recorders
 * ({@link com.humanfactor.emf.repository.client.ApiChangeRecorder},
 * {@link com.humanfactor.emf.repository.client.ChangeRecorder}), conflict detection, and the typed sync outcomes
 * ({@link com.humanfactor.emf.repository.client.SyncResults}).
 *
 * <p><b>Which door?</b> Most callers do not start here. The documented entry point is the
 * {@link com.humanfactor.emf.repository.client.workspace workspace façade} — {@code WorkspaceSdk} /
 * {@code WorkspaceProject} — which owns a {@code ProjectSpace}, installs the recorder, and drives a controller for
 * you, so the everyday flow is a handful of verbs rather than the whole kit. Reach into these types directly only for
 * custom orchestration; the RCP workbench, {@code repository-clientkit}, and the conformance TCK do.
 *
 * <p>This layering is documentation and naming only — nothing moved. The invariant is enforced by an ArchUnit rule
 * ({@code ModuleBoundaryTest#thePowerLayerDoesNotDependOnTheWorkspaceFacade}): the façade sits above this layer, never
 * the reverse.
 */
package com.humanfactor.emf.repository.client;
