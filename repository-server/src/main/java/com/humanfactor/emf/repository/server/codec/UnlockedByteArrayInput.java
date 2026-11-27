package com.humanfactor.emf.repository.server.codec;

import java.io.InputStream;
import java.util.Objects;

/**
 * A slice of a byte array read as a stream, without a lock: {@link java.io.ByteArrayInputStream} without the
 * {@code synchronized} on every call (Sonoteca D-1028).
 *
 * <p>The version codec and {@link BlobBackedProject} read every stored version and every lazily decoded element
 * through {@code DataInputStream}, which calls its source once for each tag, length and string. Over a
 * {@code ByteArrayInputStream} each of those calls takes the stream's monitor. Profiling a 628,146-element checkout,
 * that read was a fifth of the server's own time, and {@code readFully} above it another eighth. A codec's
 * stream is read by the one thread that made it, so there was nothing for the monitor to protect.
 *
 * <p>The behaviour is {@code ByteArrayInputStream}'s for the calls the codec makes: {@link #read()},
 * {@link #read(byte[], int, int)} and {@link #skip}, with the same end of slice. Nothing here marks, resets or asks
 * {@code available}, so neither does this; they stay {@code InputStream}'s defaults.
 */
final class UnlockedByteArrayInput extends InputStream {

    private final byte[] buf;
    private int pos;
    private final int end;

    /** The {@code length} bytes of {@code buf} from {@code offset}, or to its end if that comes first. */
    UnlockedByteArrayInput(byte[] buf, int offset, int length) {
        this.buf = Objects.requireNonNull(buf, "buf");
        this.pos = offset;
        this.end = Math.min(offset + length, buf.length);
    }

    @Override
    public int read() {
        return pos < end ? buf[pos++] & 0xff : -1;
    }

    @Override
    public int read(byte[] b, int off, int len) {
        Objects.checkFromIndexSize(off, len, b.length);
        if (pos >= end) {
            return -1;
        }
        int n = Math.min(len, end - pos);
        System.arraycopy(buf, pos, b, off, n);
        pos += n;
        return n;
    }

    @Override
    public long skip(long n) {
        long k = Math.max(0, Math.min(n, end - pos));
        pos += (int) k;
        return k;
    }
}
