/**
 * Commit and update view-models for the workbench (milestone M5, drill-down
 * {@code docs/design/vellum-rcp-commit-update-dialogs.md}). {@link com.vellum.workbench.core.sync.CommitViewModel}
 * and {@link com.vellum.workbench.core.sync.UpdateViewModel} preview an operation tree
 * ({@link com.vellum.workbench.core.sync.OperationCounts} + {@link com.vellum.workbench.core.sync.OperationRenderer})
 * and then drive commit/update through the {@link com.vellum.workbench.core.sync.SyncGateway} seam (whose
 * production binding wraps {@code SynchronizationController} + {@code Canonization}). SWT-free and
 * headless-testable.
 */
package com.vellum.workbench.core.sync;
