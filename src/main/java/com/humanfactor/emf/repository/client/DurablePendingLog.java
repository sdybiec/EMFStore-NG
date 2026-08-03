package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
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
 * bytes) and {@code force}d to disk. On recovery, {@link #readAll()} reads records
 * until it reaches the end or a <b>torn final record</b> (a length prefix or body that
 * runs past end-of-file) — which is discarded, never half-applied. This gives the
 * "append-then-fsync; a torn final record is dropped" property from §14.2.
 */
final class DurablePendingLog implements Closeable {

    private final FileChannel channel;

    DurablePendingLog(Path file) throws IOException {
        this.channel = FileChannel.open(file,
                StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
    }

    /** Durably appends one operation. */
    void append(AbstractOperation operation) {
        try {
            byte[] bytes = serialize(operation);
            ByteBuffer buf = ByteBuffer.allocate(Integer.BYTES + bytes.length);
            buf.putInt(bytes.length).put(bytes).flip();
            channel.position(channel.size());
            while (buf.hasRemaining()) {
                channel.write(buf);
            }
            channel.force(false); // fsync the record before returning
        } catch (IOException e) {
            throw new UncheckedIOException("cannot append to pending log", e);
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

    private static byte[] serialize(AbstractOperation operation) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(operation);
        }
        return bytes.toByteArray();
    }

    private static AbstractOperation deserialize(byte[] bytes) throws IOException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return (AbstractOperation) in.readObject();
        } catch (ClassNotFoundException e) {
            throw new IOException("corrupt pending-log record", e);
        }
    }
}
