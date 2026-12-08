package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;

import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Append-only, crash-consistent log of pending operations (spec §14.2).
 *
 * <p>Each operation is written as a <b>checksummed record</b>: a marker, the body's length, a CRC-32 over the length
 * and the body, then the body — {@code [-3][len][crc][body]}, integers big-endian. On recovery, {@link #readAll()}
 * reads the <b>longest valid prefix</b>: it stops at the first record that runs past end-of-file (torn) or whose
 * checksum does not match (corrupt), and nothing from there on is returned, never half-applied.
 *
 * <h2>Why a checksum, when a length already caught a torn record</h2>
 * A length catches a record that is <em>short</em>. It cannot catch one that is the right length with the wrong
 * contents — which is what a filesystem leaves when it commits a file's new size before the data blocks, so the
 * unwritten part reads back as zeros. Before records carried a checksum, such a record decoded as an operation:
 * at best a decode failure that refused to open the workspace, at worst a different operation than the user made.
 *
 * <h2>Why everything after a bad record goes too</h2>
 * A later operation can depend on an earlier one — an edit of an element a create made — so replaying past a gap
 * could apply something to state that never existed. Under sync-each a bad record can only be the last one; under
 * group-commit the records after it were not yet fsynced either, which is the window that policy already states.
 *
 * <p>The marker is negative, like the base-version stamp's, so it cannot be mistaken for the length of an older
 * record. Records written before checksums existed — a bare {@code [len][body]} — are still read, unchecked, so a
 * log from an earlier version survives the upgrade. They are never written. The browser's {@code records.ts}
 * writes the same bytes; {@code ARecordIsFramedTheSameOnBothPlatformsTest} and its TypeScript twin pin them.
 *
 * <p>Two fsync policies (see {@code syncEachRecord}):
 * <ul>
 *   <li><b>sync-each</b> — {@code force} after every {@link #append}: each recorded op
 *       survives even a power loss before it returns. Correct, but every record pays an
 *       fsync (~1&nbsp;ms), so an offline edit burst is fsync-bound.</li>
 *   <li><b>group-commit</b> — {@link #append} only <em>writes</em> the record (so it is
 *       durable across a process restart, the §14.2 property, since the bytes are in the
 *       file); the fsync is batched into an explicit {@link #flush} sync point, amortizing
 *       one fsync over many records. The window a power loss can drop is bounded by how
 *       often the caller flushes.</li>
 * </ul>
 * A torn final record is handled identically under both — {@code append} always writes a
 * whole record, so recovery still drops only an incomplete tail.
 */
@com.humanfactor.emf.repository.GwtIncompatible // filesystem impl — stripped from the browser transpile
final class DurablePendingLog implements Closeable {

    private final Path file;
    private final FileChannel channel;
    private final boolean syncEachRecord;
    private boolean unsynced; // group-commit: writes appended since the last flush

    /**
     * This descriptor's entry in the process-wide registry, so a rename can refuse to replace a file another
     * holder is still on. Registered after the channel opens and released in {@link #close()}.
     */
    private final OpenPendingLogs.Holder registration;

    DurablePendingLog(Path file) throws IOException {
        this(file, true); // default: strict per-record fsync
    }

    DurablePendingLog(Path file, boolean syncEachRecord) throws IOException {
        this.file = file;
        this.channel = FileChannel.open(file,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.syncEachRecord = syncEachRecord;
        this.registration = OpenPendingLogs.opened(file);
    }

    /**
     * Magic length prefix marking a <b>base-version stamp</b> at the head of the file, and the same slot once it has
     * been cleared. A record starts with {@link #RECORD} or, if written before checksums, a non-negative length, so
     * no stamp marker can be mistaken for one.
     *
     * <h2>Why a stamp lives in the log at all</h2>
     * A rebase changes two things at once — the pending batch and the base version the batch is expressed against —
     * and they live in two files with no atomicity between them. A power loss in between leaves the merged batch
     * paired with the pre-merge base, which is the state open finding&nbsp;#5 traces a duplicated operation in
     * permanent history back to. One file can be replaced atomically by a rename; two cannot. So the base version
     * rides <em>inside</em> the file the rename swaps, and recovery reads it from there.
     *
     * <p>The slot is cleared rather than removed, by flipping the magic in place, so clearing is one small
     * positioned write instead of rewriting the whole log.
     */
    private static final int STAMP = -1;
    private static final int STAMP_CLEARED = -2;

    /**
     * The checksummed stamp, live and retired: {@code [marker][len][crc32(len, body)][body]}, the record framing's
     * shape. Written since 2026-12-08; the unchecked {@link #STAMP} is still read, so a log stamped by an earlier
     * version survives the upgrade. The checksum leaves out the marker on purpose: retiring a stamp flips the marker
     * in place, and a checksum over it would make every retired stamp read as damaged.
     */
    private static final int STAMP_CHECKED = -4;
    private static final int STAMP_CHECKED_CLEARED = -5;

    /** Marks a checksummed record: {@code [RECORD][len][crc32(len, body)][body]}. See the class javadoc. */
    static final int RECORD = -3;

    /**
     * Where the next record goes: the end of the valid prefix, or {@code -1} when not yet known. Never the file's
     * size — a torn or corrupt tail sits between the two, and a record appended behind it would be unreachable,
     * because recovery stops at the tail. This was the case until checksums were added: the append went to
     * {@code channel.size()}, after any torn bytes, and the torn record's length prefix then claimed it.
     */
    private long end = -1;

    /**
     * Writes the base-version stamp at the head of an <b>empty</b> log — the staged file a rebase is building.
     *
     * <p>Only meaningful before any record is appended, which is the only way it is used: a stamp exists to be
     * swapped in with the batch it belongs to, and a stamp added later would not have been paired with anything.
     */
    /**
     * Stamps the base version <b>and the commit token</b> into the head of the log file itself.
     *
     * <h2>Why the token is in here and not only in the sidecar</h2>
     * {@code FilePendingLog.rebase} stages this file, fsyncs it and renames it into place — one atomic instant —
     * and only then writes the header sidecar. A power loss between the rename and that write leaves the NEW
     * batch beside the OLD sidecar, so a token read from the sidecar would belong to a batch that is no longer
     * there. Carrying it here puts it inside the atomic step with the operations it covers.
     *
     * <p>The body is {@code baseVersion \n commitToken}, with the token empty when there is none. The separator
     * is always written, so "this stamp says there is no token" is distinguishable from an older stamp that
     * carried no token field at all — the second falls back to the sidecar, which is what it has always done.
     */
    void writeStamp(String baseVersion, String commitToken) {
        try {
            byte[] bytes = (baseVersion + '\n' + (commitToken == null ? "" : commitToken))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ByteBuffer buf = ByteBuffer.allocate(3 * Integer.BYTES + bytes.length);
            buf.putInt(STAMP_CHECKED).putInt(bytes.length).putInt(crc32(bytes.length, bytes)).put(bytes).flip();
            channel.position(0);
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            unsynced = true;
            end = -1; // the stamp moved the start of the records
        } catch (IOException e) {
            throw new UncheckedIOException("cannot stamp pending log", e);
        }
    }

    /**
     * The base version this log was swapped in with, or {@code null} when it carries no live stamp.
     *
     * <h2>A live stamp that cannot be read is refused, not skipped</h2>
     * A stamp is live only between a rebase's rename and its sidecar write, and in that window the sidecar names the
     * base from <em>before</em> the merge. Reading past a damaged stamp to the sidecar therefore pairs the rebased
     * batch with the pre-merge base — the pairing finding&nbsp;#5 traced a duplicated operation in permanent history
     * back to. That is what a torn stamp did until 2026-12-08 ("fall back to the sidecar rather than trust half of
     * one"), and a checksum that detected damage and then did the same would only have moved the problem.
     *
     * <p>So a live stamp that is torn, or whose checksum does not match, throws {@link UnreadablePendingLogStampException}.
     * The batch is left exactly where it is, and nothing is paired with a base the stamp did not name. A retired
     * stamp is never read for its contents, so it is never refused.
     */
    String stamp() {
        try {
            if (channel.size() < Integer.BYTES) {
                return null;
            }
            int marker = readInt(0);
            if (marker != STAMP && marker != STAMP_CHECKED) {
                return null;
            }
            boolean checked = marker == STAMP_CHECKED;
            int headBytes = (checked ? 3 : 2) * Integer.BYTES;
            if (headBytes > channel.size()) {
                throw new UnreadablePendingLogStampException(file, "it is torn inside its head");
            }
            int len = readInt(Integer.BYTES);
            if (len < 0 || (long) headBytes + len > channel.size()) {
                throw new UnreadablePendingLogStampException(file, "it is torn: its body runs past the end of the file");
            }
            ByteBuffer body = ByteBuffer.allocate(len);
            readFully(body, headBytes);
            if (checked && crc32(len, body.array()) != readInt(2L * Integer.BYTES)) {
                throw new UnreadablePendingLogStampException(file, "its checksum does not match its contents");
            }
            return new String(body.array(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read pending log stamp", e);
        }
    }

    /**
     * Retires the stamp, so the header sidecar is authoritative again — one four-byte write, not a rewrite.
     *
     * <p>Called whenever the header is written for a reason other than a rebase. The stamp is only more current
     * than the sidecar in the instant between a rebase's rename and its header write; every later header write
     * makes the sidecar the newer of the two, and a stamp left behind would then answer with a stale base.
     */
    void clearStamp() {
        try {
            if (channel.size() < Integer.BYTES) {
                return;
            }
            int marker = readInt(0);
            if (marker != STAMP && marker != STAMP_CHECKED) {
                return;
            }
            int retired = marker == STAMP_CHECKED ? STAMP_CHECKED_CLEARED : STAMP_CLEARED;
            ByteBuffer cleared = ByteBuffer.allocate(Integer.BYTES).putInt(retired).flip();
            channel.position(0);
            while (cleared.hasRemaining()) {
                channel.write(cleared);
            }
            channel.force(false);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot clear pending log stamp", e);
        }
    }

    /** Appends one operation; fsyncs it immediately under sync-each, else defers to {@link #flush}. */
    void append(AbstractOperation operation) {
        try {
            ByteBuffer buf = frame(serialize(operation));
            if (end < 0 || end > channel.size()) {
                end = scan(null); // unknown, or the file is shorter than this handle last saw: find the end again
            }
            long at = end;
            while (buf.hasRemaining()) {
                at += channel.write(buf, at);
            }
            end = at;
            if (syncEachRecord) {
                channel.force(false); // fsync the record before returning
            } else {
                unsynced = true; // durable to a process restart; fsync batched to flush()
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot append to pending log", e);
        }
    }

    /** Group-commit sync point: fsyncs any records appended since the last flush (a no-op otherwise). */
    void flush() {
        try {
            if (unsynced) {
                channel.force(false);
                unsynced = false;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot flush pending log", e);
        }
    }

    /**
     * Forces this log to stable storage whether or not anything is pending an fsync.
     *
     * <p>{@link #flush()} is conditional on {@code unsynced}, which is right for a group-commit sync point and
     * wrong for staging a replacement log: a rewrite to an <em>empty</em> batch appends nothing, so nothing is
     * marked unsynced, and a conditional flush would rename a file that was never forced. The whole value of the
     * staged file is that it is durable before it replaces anything.
     */
    void flushAlways() {
        try {
            channel.force(true);
            unsynced = false;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot flush pending log", e);
        }
    }

    /** Reads the longest valid prefix of records; a torn or corrupt record ends it (§14.2). */
    List<AbstractOperation> readAll() {
        List<AbstractOperation> out = new ArrayList<>();
        try {
            scan(out);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read pending log", e);
        }
        return out;
    }

    /**
     * Walks the log from the start and returns where its valid prefix ends, adding each record's operation to
     * {@code into} when it is not null. The one reader of the format, so {@link #readAll} and the position
     * {@link #append} writes at cannot disagree about where the log stops.
     */
    private long scan(List<AbstractOperation> into) throws IOException {
        long size = channel.size();
        long pos = 0;
        while (pos + Integer.BYTES <= size) {
            int first = readInt(pos);
            long next;
            if (pos == 0 && (first == STAMP || first == STAMP_CLEARED
                    || first == STAMP_CHECKED || first == STAMP_CHECKED_CLEARED)) {
                // The base-version stamp, live or retired: skipped here by its length, and judged by stamp(). The
                // records after it carry their own checksums, so a damaged stamp cannot make one of them read wrong.
                long head = (first == STAMP_CHECKED || first == STAMP_CHECKED_CLEARED ? 3L : 2L) * Integer.BYTES;
                if (pos + head > size) {
                    break;
                }
                int payload = readInt(pos + Integer.BYTES);
                if (payload < 0 || pos + head + payload > size) {
                    break;
                }
                pos += head + payload;
                continue;
            } else if (first == RECORD) {
                if (pos + 3L * Integer.BYTES > size) {
                    break; // torn inside the record's head
                }
                int len = readInt(pos + Integer.BYTES);
                int crc = readInt(pos + 2L * Integer.BYTES);
                long bodyStart = pos + 3L * Integer.BYTES;
                if (len < 0 || bodyStart + len > size) {
                    break; // torn: the body runs past the end
                }
                ByteBuffer body = ByteBuffer.allocate(len);
                readFully(body, bodyStart);
                if (crc32(len, body.array()) != crc) {
                    break; // the right length, the wrong contents
                }
                if (into != null) {
                    into.add(deserialize(body.array()));
                }
                next = bodyStart + len;
            } else if (first >= 0) {
                // A record written before checksums: read, unchecked, so an older log survives the upgrade.
                long bodyStart = pos + Integer.BYTES;
                if (bodyStart + first > size) {
                    break;
                }
                if (into != null) {
                    ByteBuffer body = ByteBuffer.allocate(first);
                    readFully(body, bodyStart);
                    into.add(deserialize(body.array()));
                }
                next = bodyStart + first;
            } else {
                break; // no record starts like this: what follows is not the log
            }
            pos = next;
        }
        return pos;
    }

    /** One operation's bytes as a checksummed record, ready to write. */
    static ByteBuffer frame(byte[] bytes) {
        ByteBuffer buf = ByteBuffer.allocate(3 * Integer.BYTES + bytes.length);
        buf.putInt(RECORD).putInt(bytes.length).putInt(crc32(bytes.length, bytes)).put(bytes).flip();
        return buf;
    }

    /** CRC-32 (IEEE, as {@code java.util.zip.CRC32}) over the big-endian length and then the body. */
    static int crc32(int length, byte[] body) {
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(ByteBuffer.allocate(Integer.BYTES).putInt(length).array());
        crc.update(body);
        return (int) crc.getValue();
    }

    private int readInt(long position) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES);
        readFully(buf, position);
        return buf.getInt(0);
    }

    /** Empties the log (called after a confirmed commit or on canonize-rewrite). */
    void clear() {
        try {
            channel.truncate(0);
            channel.force(true);
            unsynced = false;
            end = 0;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot clear pending log", e);
        }
    }

    /**
     * Closes the channel and releases the registration.
     *
     * <p>The deregistration is in a {@code finally} on purpose: a close that fails still leaves the descriptor
     * unusable, and an entry kept for it would refuse every later rename with a stack pointing at a handle nobody
     * can close — a guard that cannot be satisfied is worse than no guard.
     */
    @Override
    public void close() throws IOException {
        try {
            channel.close();
        } finally {
            OpenPendingLogs.closed(registration);
        }
    }

    private void readFully(ByteBuffer buf, long position) throws IOException {
        long p = position;
        while (buf.hasRemaining()) {
            int n = channel.read(buf, p);
            if (n < 0) {
                throw new IOException("unexpected end of pending log");
            }
            p += n;
        }
    }

    // Compact tagged-binary record via WireCodec — no Java per-record class descriptors (spec §14.2).
    private static byte[] serialize(AbstractOperation operation) {
        return WireCodec.encodeOpBinary(operation);
    }

    private static AbstractOperation deserialize(byte[] bytes) {
        return WireCodec.decodeOpBinary(bytes);
    }
}
