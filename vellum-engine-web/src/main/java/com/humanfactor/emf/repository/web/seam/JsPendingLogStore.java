package com.humanfactor.emf.repository.web.seam;

import elemental2.core.Uint8Array;
import jsinterop.annotations.JsPackage;
import jsinterop.annotations.JsType;

/**
 * The JsInterop view of the {@code vellum-client-web} {@code PendingLogStore} (its OPFS-backed implementation). Every
 * method is <b>synchronous</b> — the OPFS synchronous access handle honors the seam's durable-before-return contract in
 * a Web Worker — so {@link BridgedPendingLog} adapts it straight to the Java {@code PendingLog} seam. Records are opaque
 * {@code Uint8Array}s; the Java side frames each operation via {@code WireCodec}.
 *
 * <p>Scaffold: how the concrete TS store is presented to J2CL (a passed-in object vs a module import vs Closure
 * externs) is settled on the first transpile; the structural {@code Object} mapping here is the placeholder.
 */
@JsType(isNative = true, namespace = JsPackage.GLOBAL, name = "Object")
public interface JsPendingLogStore {
  void append(Uint8Array record);

  void flush();

  Uint8Array[] readAll();

  void clear();

  void writeHeader(JsPendingLogHeader header);

  /** Installs {@code records} and {@code header} as the whole log, all or nothing — the store's atomic swap. */
  void replace(Uint8Array[] records, JsPendingLogHeader header);

  JsPendingLogHeader readHeader();

  void close();
}
