package com.humanfactor.emf.repository.web.seam;

import elemental2.core.Uint8Array;
import elemental2.promise.Promise;
import jsinterop.annotations.JsPackage;
import jsinterop.annotations.JsType;

/**
 * The JsInterop view of the {@code vellum-client-web} {@code WorkspaceStore} (its IndexedDB-backed implementation) —
 * durable registry and per-project base-state snapshots (ADR 0015 phase 2.4). Every I/O method is <b>asynchronous</b>
 * ({@code Promise}-returning), because IndexedDB is async-only. It is therefore <em>not</em> adapted to a synchronous
 * Java {@code WorkspaceStore}: the Web Worker pre-loads the registry (and any snapshot a checkout needs) into memory
 * before invoking the synchronous engine, and flushes writes after — see the package note. {@code projectSlot} is a
 * pure key mint, so it stays synchronous.
 *
 * <p>Registry and snapshot payloads are opaque {@code Uint8Array} blobs the engine serializes via {@code WireCodec}.
 */
@JsType(isNative = true, namespace = JsPackage.GLOBAL, name = "Object")
public interface JsWorkspaceStore {
  /** Resolves the registry blob, or null when none has been written. */
  Promise<Uint8Array> loadRegistry();

  Promise<Void> saveRegistry(Uint8Array bytes);

  /** Resolves the snapshot blob for a slot key, or null when absent. */
  Promise<Uint8Array> readSnapshot(String stateKey);

  Promise<Void> writeSnapshot(String stateKey, Uint8Array bytes);

  Promise<Void> deleteProject(String stateKey);

  /** The opaque slot key for a project id (synchronous — a pure derivation). */
  String projectSlot(String projectId);

  void close();
}
