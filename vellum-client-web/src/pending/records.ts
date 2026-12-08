/**
 * The on-disk framing of the durable pending-op log — a faithful port of the Java `DurablePendingLog` record format
 * (ADR 0015 phase 2). Each operation is one **length-prefixed record**: a 4-byte big-endian length followed by the
 * operation's serialized bytes. The bytes themselves are opaque here — the transpiled engine produces them (via
 * `WireCodec`) and hands them across the seam; this module only frames and unframes, so the browser store never needs
 * to understand an operation's structure.
 *
 * <p>Matching the Java framing byte-for-byte (big-endian length, whole-record append) means a log written by one side
 * is readable by the other, and — the property that matters most — recovery drops a **torn trailing record** (a partial
 * write from a crash) rather than half-applying it, exactly as `DurablePendingLog.readAll` does.
 */

const LENGTH_BYTES = 4;

/** Frames one operation's bytes as a length-prefixed record. */
export function encodeRecord(body: Uint8Array): Uint8Array {
  const out = new Uint8Array(LENGTH_BYTES + body.length);
  new DataView(out.buffer).setInt32(0, body.length, false); // big-endian, mirroring java.nio ByteBuffer.putInt
  out.set(body, LENGTH_BYTES);
  return out;
}

/**
 * Reads back every intact record in order. A trailing record whose length prefix or body runs past the end of the
 * buffer — a crash mid-append — is discarded, never returned half-read (spec §14.2). Returned slices are views into
 * `buffer`; copy them if the buffer will be mutated.
 */
export function decodeAll(buffer: Uint8Array): Uint8Array[] {
  const out: Uint8Array[] = [];
  const view = new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
  let pos = 0;
  while (pos + LENGTH_BYTES <= buffer.length) {
    const len = view.getInt32(pos, false);
    const bodyStart = pos + LENGTH_BYTES;
    if (len < 0 || bodyStart + len > buffer.length) {
      break; // torn final record → discard
    }
    out.push(buffer.subarray(bodyStart, bodyStart + len));
    pos = bodyStart + len;
  }
  return out;
}

/**
 * The length of the longest prefix of `buffer` made of whole records — where {@link decodeAll} stops. A store cuts its
 * file back to this on recovery, so a torn last record is removed rather than left for the next append to land behind:
 * left in place, its length prefix would claim the bytes of the record appended after it.
 */
export function intactLength(buffer: Uint8Array): number {
  const view = new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
  let pos = 0;
  while (pos + LENGTH_BYTES <= buffer.length) {
    const len = view.getInt32(pos, false);
    if (len < 0 || pos + LENGTH_BYTES + len > buffer.length) break;
    pos += LENGTH_BYTES + len;
  }
  return pos;
}

/** Concatenates byte chunks into one buffer (append is buffer + newly-framed record). */
export function concatBytes(chunks: Uint8Array[]): Uint8Array {
  let total = 0;
  for (const c of chunks) total += c.length;
  const out = new Uint8Array(total);
  let at = 0;
  for (const c of chunks) {
    out.set(c, at);
    at += c.length;
  }
  return out;
}
