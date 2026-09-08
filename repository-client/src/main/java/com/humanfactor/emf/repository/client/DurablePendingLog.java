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

    DurablePendingLog(Path file) throws IOException {
        this(file, true); // default: strict per-record fsync
    }

    DurablePendingLog(Path file, boolean syncEachRecord) throws IOException {
        this.channel = FileChannel.open(file,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        this.syncEachRecord = syncEachRecord;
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

    @Override
    public void close() throws IOException {
        channel.close();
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
