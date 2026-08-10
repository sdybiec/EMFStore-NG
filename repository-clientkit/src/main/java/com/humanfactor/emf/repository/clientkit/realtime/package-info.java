/**
 * Real-time auto-update for the workbench (spec: event-based real-time updates).
 * {@link com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater} watches a checked-out project through the
 * {@link com.humanfactor.emf.repository.clientkit.realtime.RemoteCommitNotifier} seam and, when another client commits, runs the
 * project's {@code SyncGateway.update()} (guarded by {@link com.humanfactor.emf.repository.clientkit.realtime.UpdateGuard}) and
 * reports the outcome — refreshing views and handing conflicts to the Merge Wizard rather than merging silently.
 * The production {@link com.humanfactor.emf.repository.clientkit.realtime.NotificationTransportCommitNotifier} wraps the SDK
 * {@code NotificationTransport} version-event bus. SWT-free and headless-testable.
 */
package com.humanfactor.emf.repository.clientkit.realtime;
