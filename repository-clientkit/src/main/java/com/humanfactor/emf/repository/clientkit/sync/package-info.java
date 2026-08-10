/**
 * Commit and update view-models for the workbench (milestone M5, drill-down
 * {@code docs/design/vellum-rcp-commit-update-dialogs.md}). {@link com.humanfactor.emf.repository.clientkit.sync.CommitViewModel}
 * and {@link com.humanfactor.emf.repository.clientkit.sync.UpdateViewModel} preview an operation tree
 * ({@link com.humanfactor.emf.repository.clientkit.sync.OperationCounts} + {@link com.humanfactor.emf.repository.clientkit.sync.OperationRenderer})
 * and then drive commit/update through the {@link com.humanfactor.emf.repository.clientkit.sync.SyncGateway} seam (whose
 * production binding wraps {@code SynchronizationController} + {@code Canonization}). SWT-free and
 * headless-testable.
 */
package com.humanfactor.emf.repository.clientkit.sync;
