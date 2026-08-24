/**
 * The JsInterop boundary of the browser engine (ADR 0015 phase 2). The Java client tier — the operation model, change
 * packages, merge/reconciliation, conflict policy, and the {@code WorkspaceSdk} façade — is transpiled to JavaScript by
 * J2CL and reused verbatim, so a browser runs the exact merge code the desktop and CLI clients run (parity by
 * construction). The types in this package are the thin bridge between that transpiled engine and the browser seam
 * implementations shipped in {@code vellum-client-web}:
 *
 * <ul>
 *   <li>{@link com.humanfactor.emf.repository.web.seam.JsPendingLogStore} ← {@code OpfsPendingLogStore} (synchronous,
 *       so {@link com.humanfactor.emf.repository.web.seam.BridgedPendingLog} adapts it directly to the Java
 *       {@code PendingLog} seam).</li>
 *   <li>{@link com.humanfactor.emf.repository.web.seam.JsWorkspaceStore} ← {@code IndexedDbWorkspaceStore}
 *       (asynchronous — {@code Promise}-returning).</li>
 *   <li>{@link com.humanfactor.emf.repository.web.seam.JsRepositoryEndpoint} ← {@code RepositoryEndpoint}
 *       (asynchronous — {@code Promise}-returning).</li>
 * </ul>
 *
 * <p><b>Sync/async bridging.</b> The engine's Java seams are synchronous, and J2CL cannot block on a JS {@code Promise}.
 * The pending-op log is synchronous on both sides (an OPFS sync access handle in a Worker), so its bridge is direct.
 * The workspace store and the sync endpoint are asynchronous in the browser, so they are <em>not</em> adapted to a
 * synchronous Java seam: instead the Web Worker orchestration hoists their I/O out of the synchronous engine — it
 * pre-loads the registry and any needed snapshots into memory before invoking the engine, flushes after, and drives
 * network sync (commit/getChanges) at the async boundary while the synchronous merge runs against pre-fetched changes.
 * See {@code README.md}.
 *
 * <p><b>Scaffold.</b> This module is opt-in (root {@code web-engine} profile) and requires the J2CL toolchain; the
 * exact JsInterop annotations and the async-orchestration wiring are refined on the first real transpile.
 */
package com.humanfactor.emf.repository.web;
