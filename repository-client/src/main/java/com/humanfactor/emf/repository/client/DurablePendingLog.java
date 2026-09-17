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
 * <p>Each operation is written as a length-prefixed record (4-byte length + serialized
 * bytes). On recovery, {@link #readAll()} reads records until it reaches the end or a
 * <b>torn final record</b> (a length prefix or body that runs past end-of-file) — which
 * is discarded, never half-applied.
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
        this.channel = FileChannel.open(file,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.syncEachRecord = syncEachRecord;
        this.registration = OpenPendingLogs.opened(file);
    }

    /**
     * Magic length prefix marking a <b>base-version stamp</b> at the head of the file, and the same slot once it has
     * been cleared. Real records carry a non-negative length, so neither value can be mistaken for one.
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
            ByteBuffer buf = ByteBuffer.allocate(2 * Integer.BYTES + bytes.length);
            buf.putInt(STAMP).putInt(bytes.length).put(bytes).flip();
            channel.position(0);
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            unsynced = true;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot stamp pending log", e);
        }
    }

    /** The base version this log was swapped in with, or {@code null} when it carries no live stamp. */
    String stamp() {
        try {
            if (channel.size() < 2 * Integer.BYTES) {
                return null;
            }
            ByteBuffer head = ByteBuffer.allocate(2 * Integer.BYTES);
            readFully(head, 0);
            if (head.getInt(0) != STAMP) {
                return null;
            }
            int len = head.getInt(Integer.BYTES);
            if (len < 0 || 2L * Integer.BYTES + len > channel.size()) {
                return null; // torn stamp: fall back to the sidecar rather than trust half of one
            }
            ByteBuffer body = ByteBuffer.allocate(len);
            readFully(body, 2L * Integer.BYTES);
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
            ByteBuffer head = ByteBuffer.allocate(Integer.BYTES);
            readFully(head, 0);
            if (head.getInt(0) != STAMP) {
                return;
            }
            ByteBuffer cleared = ByteBuffer.allocate(Integer.BYTES).putInt(STAMP_CLEARED).flip();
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
            byte[] bytes = serialize(operation);
            ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES + bytes.length);
            buf.putInt(bytes.length).put(bytes).flip();
            channel.position(channel.size());
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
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

    /** Reads all intact records; a torn trailing record is discarded (§14.2). */
    List<AbstractOperation> readAll() {
        List<AbstractOperation> out = new ArrayList<>();
        try {
            long size = channel.size();
            long pos = 0;
            while (pos + Integer.BYTES <= size) {
                ByteBuffer lenBuf = ByteBuffer.allocate(Integer.BYTES);
                readFully(lenBuf, pos);
                int len = lenBuf.getInt(0);
                long bodyStart = pos + Integer.BYTES;
                if (pos == 0 && (len == STAMP || len == STAMP_CLEARED)) {
                    // The base-version stamp, live or retired: skipped here, read by stamp().
                    if (bodyStart + Integer.BYTES > size) {
                        break;
                    }
                    ByteBuffer stampLen = ByteBuffer.allocate(Integer.BYTES);
                    readFully(stampLen, bodyStart);
                    int payload = stampLen.getInt(0);
                    if (payload < 0 || bodyStart + Integer.BYTES + payload > size) {
                        break;
                    }
                    pos = bodyStart + Integer.BYTES + payload;
                    continue;
                }
                if (len < 0 || bodyStart + len > size) {
                    break; // torn final record → discard
                }
                ByteBuffer body = ByteBuffer.allocate(len);
                readFully(body, bodyStart);
                out.add(deserialize(body.array()));
                pos = bodyStart + len;
            }
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read pending log", e);
        }
        return out;
    }

    /** Empties the log (called after a confirmed commit or on canonize-rewrite). */
    void clear() {
        try {
            channel.truncate(0);
            channel.force(true);
            unsynced = false;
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
