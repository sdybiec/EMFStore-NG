/**
 * The on-disk framing of the durable pending-op log — the same bytes as the Java `DurablePendingLog` (ADR 0015 phase
 * 2). Each operation is one **checksummed record**: a marker, the body's length, a CRC-32 over the length and the
 * body, then the body — `[-3][len][crc][body]`, integers big-endian. The body is opaque here: the transpiled engine
 * produces it (via `WireCodec`) and hands it across the seam, so the browser store never needs to understand an
 * operation's structure.
 *
 * <p>Recovery reads the **longest valid prefix**, exactly as `DurablePendingLog.readAll` does: the first record that
 * runs past the end (torn) or fails its checksum (corrupt) ends the log, and nothing after it is returned. A length
 * alone caught a record that came back short; the checksum catches one that came back the right length with the
 * wrong contents — what a filesystem leaves when it commits a file's size before its data. And nothing after a bad
 * record is replayed, because a later operation can depend on an earlier one.
 *
 * <p>Records written before checksums — a bare `[len][body]` — are still read, unchecked, so a log from an earlier
 * version survives the upgrade; they are never written. The marker is negative, so it cannot be mistaken for one's
 * length. `test/pending.test.ts` and the Java `ARecordIsFramedTheSameOnBothPlatformsTest` pin the same bytes.
 */

const INT_BYTES = 4;
/** Marks a checksummed record. Negative, like the desktop's base-version stamp, so no older record's length matches. */
const RECORD = -3;
const RECORD_HEAD = 3 * INT_BYTES;

/** Frames one operation's bytes as a checksummed record. */
export function encodeRecord(body: Uint8Array): Uint8Array {
  const out = new Uint8Array(RECORD_HEAD + body.length);
  const view = new DataView(out.buffer);
  view.setInt32(0, RECORD, false); // big-endian, mirroring java.nio ByteBuffer.putInt
  view.setInt32(INT_BYTES, body.length, false);
  view.setInt32(2 * INT_BYTES, recordChecksum(out.subarray(INT_BYTES, 2 * INT_BYTES), body) | 0, false);
  out.set(body, RECORD_HEAD);
  return out;
}

/**
 * Reads back the longest valid prefix of records, in order. Returned slices are views into `buffer`; copy them if the
 * buffer will be mutated.
 */
export function decodeAll(buffer: Uint8Array): Uint8Array[] {
  const out: Uint8Array[] = [];
  scan(buffer, out);
  return out;
}

/**
 * The length of the longest valid prefix of `buffer` — where {@link decodeAll} stops. A store appends from here on
 * recovery, over a torn or corrupt last record rather than behind it: left in front of the next append, a torn
 * record's length prefix would claim that record's bytes, and recovery would stop before reaching it.
 */
export function intactLength(buffer: Uint8Array): number {
  return scan(buffer, null);
}

/** The one reader of the format, so {@link decodeAll} and {@link intactLength} cannot disagree about where it ends. */
function scan(buffer: Uint8Array, into: Uint8Array[] | null): number {
  const view = new DataView(buffer.buffer, buffer.byteOffset, buffer.byteLength);
  let pos = 0;
  while (pos + INT_BYTES <= buffer.length) {
    const first = view.getInt32(pos, false);
    let bodyStart: number;
    let len: number;
    if (first === RECORD) {
      if (pos + RECORD_HEAD > buffer.length) break; // torn inside the record's head
      len = view.getInt32(pos + INT_BYTES, false);
      bodyStart = pos + RECORD_HEAD;
      if (len < 0 || bodyStart + len > buffer.length) break; // torn: the body runs past the end
      const body = buffer.subarray(bodyStart, bodyStart + len);
      const expected = view.getUint32(pos + 2 * INT_BYTES, false);
      if (recordChecksum(buffer.subarray(pos + INT_BYTES, pos + 2 * INT_BYTES), body) !== expected) break; // corrupt
    } else if (first >= 0) {
      len = first; // a record from before checksums: read, unchecked
      bodyStart = pos + INT_BYTES;
      if (bodyStart + len > buffer.length) break;
    } else {
      break; // no record starts like this
    }
    into?.push(buffer.subarray(bodyStart, bodyStart + len));
    pos = bodyStart + len;
  }
  return pos;
}

/** The record checksum: CRC-32 over the big-endian length bytes and then the body, as the Java side computes it. */
function recordChecksum(lengthBytes: Uint8Array, body: Uint8Array): number {
  return crc32([lengthBytes, body]);
}

const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c >>> 0;
  }
  return table;
})();

/** CRC-32 (IEEE 802.3, the polynomial of zlib and `java.util.zip.CRC32`) over the chunks in order, unsigned. */
export function crc32(chunks: Uint8Array[]): number {
  let crc = 0xffffffff;
  for (const chunk of chunks) {
    for (let i = 0; i < chunk.length; i++) crc = CRC_TABLE[(crc ^ chunk[i]!) & 0xff]! ^ (crc >>> 8);
  }
  return (crc ^ 0xffffffff) >>> 0;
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
