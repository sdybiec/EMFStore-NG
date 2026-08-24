package com.humanfactor.emf.repository.web.seam;

import com.humanfactor.emf.repository.client.PendingLog;
import com.humanfactor.emf.repository.client.PendingLogHeader;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import elemental2.core.Uint8Array;

import java.util.ArrayList;
import java.util.List;

/**
 * Adapts the browser {@link JsPendingLogStore} (OPFS, synchronous) to the transpiled engine's {@link PendingLog} seam
 * (ADR 0015 phase 2.2). The durable pending-op log is the one seam that is synchronous on both sides, so this bridge is
 * direct: the engine records/replays operations, and this class does exactly what the desktop {@code FilePendingLog}
 * does — serialize each operation with {@code WireCodec} and hand the bytes to the byte store, and vice versa. Because
 * the framing and serialization are the same {@code WireCodec} the server validates, a browser log is byte-compatible
 * with a desktop one.
 *
 * <p>This is the concrete template for a seam bridge. The asynchronous seams (workspace store, sync endpoint) are not
 * adapted this way — see the package note.
 */
public final class BridgedPendingLog implements PendingLog {

  private final JsPendingLogStore store;

  public BridgedPendingLog(JsPendingLogStore store) {
    this.store = store;
  }

  @Override
  public void append(AbstractOperation operation) {
    store.append(toUint8Array(WireCodec.encodeOpBinary(operation)));
  }

  @Override
  public void flush() {
    store.flush();
  }

  @Override
  public List<AbstractOperation> readAll() {
    Uint8Array[] records = store.readAll();
    List<AbstractOperation> ops = new ArrayList<>(records.length);
    for (Uint8Array record : records) {
      ops.add(WireCodec.decodeOpBinary(toByteArray(record)));
    }
    return ops;
  }

  @Override
  public void clear() {
    store.clear();
  }

  @Override
  public void writeHeader(String projectId, VersionId baseVersion, String commitToken) {
    store.writeHeader(JsPendingLogHeader.of(projectId, baseVersion == null ? null : baseVersion.value(), commitToken));
  }

  @Override
  public PendingLogHeader readHeader() {
    JsPendingLogHeader header = store.readHeader();
    if (header == null) {
      return null; // recover() reads the header; a fresh log has none written yet
    }
    VersionId base = header.baseVersion == null ? null : VersionId.of(header.baseVersion);
    return new PendingLogHeader(header.projectId, base, header.commitToken);
  }

  @Override
  public void close() {
    store.close();
  }

  // ---- byte[] <-> Uint8Array -------------------------------------------------------------------------------------
  // J2CL represents a Java byte[] as a JS Int8Array; the element-wise copy below is the obviously-correct form (byte
  // is signed, Uint8Array unsigned, so mask on the way out and narrow on the way in). A zero-copy Uint8Array view over
  // the same backing buffer is a later optimization — verify the elemental2 accessor names on the first transpile.

  private static Uint8Array toUint8Array(byte[] bytes) {
    Uint8Array out = new Uint8Array(bytes.length);
    for (int i = 0; i < bytes.length; i++) {
      out.setAt(i, (double) (bytes[i] & 0xFF));
    }
    return out;
  }

  private static byte[] toByteArray(Uint8Array array) {
    int length = array.length;
    byte[] out = new byte[length];
    for (int i = 0; i < length; i++) {
      out[i] = (byte) (int) (double) array.getAt(i);
    }
    return out;
  }
}
