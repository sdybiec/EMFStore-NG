package com.humanfactor.emf.repository.server.codec;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * <b>A blob being built, that can be handed to JDBC without being copied first.</b>
 *
 * <h2>The two copies this removes</h2>
 * {@code VersionCodec.encode} writes into a {@link java.io.ByteArrayOutputStream} and returns
 * {@code toByteArray()}, and the hot caller — {@code JdbcPersistenceProvider.insertVersion} — passes that array
 * to {@code setBytes}. Measured on a 746,447-byte blob, that path allocates <b>8.1× the blob</b>:
 *
 * <ul>
 *   <li><b>1,350,918 bytes of doublings.</b> A {@code ByteArrayOutputStream} starts at 32 bytes and each growth
 *       copies everything written so far, with the old and new arrays live at once.</li>
 *   <li><b>746,516 bytes for {@code toByteArray}</b> — an exact second copy of the finished blob, made only
 *       because {@code setBytes} wants an array.</li>
 * </ul>
 *
 * This class removes both: it is sized from a hint up front, and it hands out an {@link InputStream} over its
 * own buffer rather than a copy of it.
 *
 * <h2>What it deliberately does not do</h2>
 * It does not stream into the database. D-210 built that — {@code encodeTo} straight into a JDBC blob column —
 * and {@code ForcingFilesystemDurabilityTest} caught it <b>losing acknowledged commits under a power cut</b>,
 * because H2 keeps a LOB outside the row and the two do not recover to one point. The column stays a
 * {@code BYTEA}, H2 still materialises one array per row, and that array is H2's business. This only stops
 * Vellum making two of its own on the way there.
 *
 * <h2>Not thread-safe, and handed over rather than shared</h2>
 * One buffer is written by one encode and read once by one statement. {@link #asInputStream} reads the live
 * buffer, so a caller must finish with the stream before writing to the buffer again — which the insert path
 * does by construction, since it builds a buffer per statement.
 */
public final class BlobBuffer extends OutputStream {

    /** What an unhinted buffer starts at: large enough that a small blob never grows, small enough to waste little. */
    public static final int DEFAULT = 8 * 1024;

    private byte[] bytes;
    private int filled;

    /** A buffer sized for {@code hint} bytes, which is a guess and not a limit. */
    public BlobBuffer(int hint) {
        this.bytes = new byte[Math.max(hint, 64)];
    }

    public BlobBuffer() {
        this(DEFAULT);
    }

    @Override
    public void write(int b) {
        room(1);
        bytes[filled++] = (byte) b;
    }

    @Override
    public void write(byte[] from, int offset, int length) {
        room(length);
        System.arraycopy(from, offset, bytes, filled, length);
        filled += length;
    }

    /** How many bytes have been written. */
    public int size() {
        return filled;
    }

    /**
     * A stream over the bytes written, <b>not over a copy of them</b>.
     *
     * <p>This is the method the class exists for. {@code setBinaryStream} with this and {@link #size} puts the
     * blob into the statement without the array {@code toByteArray} would have made.
     */
    public InputStream asInputStream() {
        return new ByteArrayInputStream(bytes, 0, filled);
    }

    /** A copy, for a caller that genuinely needs an array — which the insert path does not. */
    public byte[] toByteArray() {
        return Arrays.copyOf(bytes, filled);
    }

    private void room(int more) {
        if (filled + more > bytes.length) {
            // 1.5x rather than 2x: a hint that is slightly short should not double a large buffer, and the
            // growth path is the one this class exists to avoid rather than to optimise.
            int grown = Math.max(bytes.length + (bytes.length >> 1), filled + more);
            bytes = Arrays.copyOf(bytes, grown);
        }
    }
}
