package com.humanfactor.emf.repository.web;

import com.humanfactor.emf.repository.web.seam.BridgedPendingLog;
import com.humanfactor.emf.repository.web.seam.JsPendingLogStore;
import com.humanfactor.emf.repository.web.seam.JsRepositoryEndpoint;
import com.humanfactor.emf.repository.web.seam.JsWorkspaceStore;

import jsinterop.annotations.JsType;

/**
 * The JavaScript entry point of the transpiled Vellum engine (ADR 0015 phase 2) — the object a Web Worker constructs
 * and drives. It is built with the three browser seam implementations from {@code vellum-client-web} and exposes the
 * {@code WorkspaceSdk}-shaped surface (open → login → share/checkout → edit/commit/update/resolve) to the worker, so the
 * same, server-validated merge/protocol code the desktop runs also runs in the browser.
 *
 * <p><b>Scaffold.</b> The bodies below are placeholders. The pending-log seam is wired directly (it is synchronous on
 * both sides) via {@link BridgedPendingLog}; the asynchronous workspace-store and endpoint seams are held by the worker
 * orchestration layer, which pre-loads/flushes storage and hoists network I/O around the synchronous engine (see the
 * package note). Completing this — building the {@code WorkspaceSdk} over the bridged/cached seams and exposing its
 * verbs as {@code Promise}-returning {@code @JsMethod}s — is the work that follows the first successful transpile, and
 * is gated by the conformance TCK plus the merge-algebra fixture suite (byte-for-byte parity with the Java client).
 */
@JsType(namespace = "vellum")
public final class VellumEngine {

  private final BridgedPendingLog pendingLog;
  private final JsWorkspaceStore workspaceStore;
  private final JsRepositoryEndpoint endpoint;

  private VellumEngine(JsPendingLogStore pendingLog, JsWorkspaceStore workspaceStore, JsRepositoryEndpoint endpoint) {
    this.pendingLog = new BridgedPendingLog(pendingLog); // synchronous seam → adapted directly to the engine
    this.workspaceStore = workspaceStore; // asynchronous seam → driven by the worker orchestration
    this.endpoint = endpoint; // asynchronous seam → driven by the worker orchestration
  }

  /**
   * Creates the engine from the browser seams. Called once per worker with the {@code OpfsPendingLogStore},
   * {@code IndexedDbWorkspaceStore}, and {@code RepositoryEndpoint} instances constructed in {@code vellum-client-web}.
   */
  public static VellumEngine create(
      JsPendingLogStore pendingLog, JsWorkspaceStore workspaceStore, JsRepositoryEndpoint endpoint) {
    return new VellumEngine(pendingLog, workspaceStore, endpoint);
  }

  // The WorkspaceSdk-shaped verbs are exposed here as the transpile is completed. They return Promises where an
  // operation crosses the async storage/network boundary (e.g. checkout, commit, update); a purely local edit that
  // touches only the synchronous pending log resolves synchronously. Left unimplemented in the scaffold so the module's
  // shape is reviewable without asserting behavior the transpile has not yet been built to verify.
}
