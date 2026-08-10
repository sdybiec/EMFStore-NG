/**
 * Real-time auto-update for the workbench (spec: event-based real-time updates).
 * {@link com.vellum.workbench.core.realtime.AutoUpdater} watches a checked-out project through the
 * {@link com.vellum.workbench.core.realtime.RemoteCommitNotifier} seam and, when another client commits, runs the
 * project's {@code SyncGateway.update()} (guarded by {@link com.vellum.workbench.core.realtime.UpdateGuard}) and
 * reports the outcome — refreshing views and handing conflicts to the Merge Wizard rather than merging silently.
 * The production {@link com.vellum.workbench.core.realtime.NotificationTransportCommitNotifier} wraps the SDK
 * {@code NotificationTransport} version-event bus. SWT-free and headless-testable.
 */
package com.vellum.workbench.core.realtime;
