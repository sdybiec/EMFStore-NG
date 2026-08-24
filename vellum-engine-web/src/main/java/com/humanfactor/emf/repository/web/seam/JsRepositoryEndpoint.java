package com.humanfactor.emf.repository.web.seam;

import elemental2.promise.Promise;
import jsinterop.annotations.JsOverlay;
import jsinterop.annotations.JsPackage;
import jsinterop.annotations.JsType;

/**
 * The JsInterop view of the {@code vellum-client-web} {@code RepositoryEndpoint} — the sync-protocol transport (commit,
 * head, changes, locking) over {@code fetch} (ADR 0015 phase 2.5). Every call is <b>asynchronous</b>
 * ({@code Promise}-returning), so, like the workspace store, it is driven from the Web Worker's async layer rather than
 * adapted to a synchronous Java seam: the worker fetches the changes a sync/merge round needs, runs the synchronous
 * merge, then commits — the network never blocks the synchronous engine. The change-package/log/operations/token
 * payloads are opaque JS values the engine produces and consumes via {@code WireCodec}.
 */
@JsType(isNative = true, namespace = JsPackage.GLOBAL, name = "Object")
public interface JsRepositoryEndpoint {
  /** {@code POST /projects/{id}/commit}. {@code idempotencyKey} may be null. Resolves the commit receipt. */
  Promise<JsCommitReceipt> commit(
      String projectId, String branch, String expectedBase, Object changePackage, Object log, String idempotencyKey);

  /** {@code GET /projects/{id}/head} → the head version id. */
  Promise<String> headOf(String projectId, String branch);

  /** {@code GET /projects/{id}/changes} → the opaque operations wire value. */
  Promise<Object> getChanges(String projectId, String from, String to);

  /** {@code POST /projects/{id}/lock} → the opaque lock token. */
  Promise<Object> acquireLock(String projectId);

  /** {@code POST /projects/{id}/unlock}. */
  Promise<Void> releaseLock(String projectId, Object token);

  /** The receipt a commit resolves to: {@code { version, branch, sequence }}. */
  @JsType(isNative = true, namespace = JsPackage.GLOBAL, name = "Object")
  final class JsCommitReceipt {
    public String version;
    public String branch;
    public double sequence;

    @JsOverlay
    public int sequenceAsInt() {
      return (int) sequence;
    }
  }
}
