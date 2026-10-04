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
 * This class removes both: it is sized from the exact encoded length up front, and it hands its own buffer to
 * {@code setBytes} rather than a copy of it.
 *
 * <h2>The correction: {@code setBinaryStream} is not free on a {@code BYTEA} column (D-219)</h2>
 * D-216 wrote this class to hand JDBC an {@link InputStream} over the buffer, on the reasoning quoted below —
 * <i>"the column stays a {@code BYTEA}, H2 still materialises one array per row, and that array is H2's
 * business"</i>. <b>That reasoning was wrong, and it cost the user a 2 GB heap.</b> Given a stream for a
 * {@code BINARY VARYING} column, H2 does not materialise one array: it spools the stream into its own LOB
 * storage and then reads the whole LOB <em>back</em> through {@code IOUtils.readBytesAndClose} to build the
 * {@code VARBINARY} value. Measured on this project's own insert statement, against file-based H2 2.3.232:
 *
 * <table border="1">
 *   <caption>Allocation during {@code executeUpdate}, and the resulting store</caption>
 *   <tr><th>blob</th><th>handed over as</th><th>allocated by the insert</th><th>{@code .mv.db} size</th></tr>
 *   <tr><td>4,128,881</td><td>{@code setBinaryStream}</td><td>17,100,664 (<b>4.14×</b>)</td><td>1.00×</td></tr>
 *   <tr><td>4,128,881</td><td>{@code setBytes}</td><td>4,137,008 (<b>1.00×</b>)</td><td>1.00×</td></tr>
 *   <tr><td>12,431,142</td><td>{@code setBinaryStream}</td><td>58,740,896 (<b>4.73×</b>)</td><td><b>3.00×</b></td></tr>
 *   <tr><td>12,431,142</td><td>{@code setBytes}</td><td>12,439,264 (<b>1.00×</b>)</td><td>1.00×</td></tr>
 * </table>
 *
 * So the stream costs four to five times the blob in allocation <em>and</em> leaves the spool behind in the
 * file. An array costs the blob and nothing else — 1.00×, to three significant figures, at both sizes.
 *
 * <h2>Why this is sized exactly rather than hinted</h2>
 * D-216 seeded the size from the last blob written, reasoning that "a project's blob changes by a few percent
 * per commit". True of steady-state editing; false of a first import, where each snapshot is substantially
 * larger than the last, so every snapshot paid at least one growth and the first paid about twenty-six. An
 * exact size comes from {@link VersionCodec#sizeOf}, which encodes to a counting sink: measured at 0.4–1.0× the
 * cost of the real encode, so about one extra second on a 490,000-element project, against a growth path that
 * holds the old array and the new one at once.
 *
 * <h2>What it deliberately does not do</h2>
 * It does not stream into the database, and the table above is now the second reason. The first is D-210's:
 * making {@code versions.data} a LOB raised the writes per commit to 4.7 fsyncs, as the cost arm of
 * {@code ForcingFilesystemDurabilityTest} reports.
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

    /**
     * A buffer sized for {@code hint} bytes, which is a guess and not a limit.
     *
     * <p>The insert path passes an exact size from {@link VersionCodec#sizeOf} rather than a guess, which is
     * what makes {@link #array} usable and what keeps the growth path — the one this class exists to avoid —
     * from running at all.
     */
    public BlobBuffer(int hint) {
        // The hint is honoured exactly when it is positive, and that is load-bearing rather than tidy: a
        // floor of 64 -- which this had -- makes `array()` unusable for anything smaller, because the buffer
        // can never become exactly full. Production blobs are megabytes so it never showed, and the test that
        // asserts the guard found it immediately (D-219). A non-positive hint gets one byte and grows.
        this.bytes = new byte[Math.max(hint, 1)];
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

    /** A copy, for a caller that does not know the size up front. */
    public byte[] toByteArray() {
        return Arrays.copyOf(bytes, filled);
    }

    /**
     * The buffer itself, for {@code setBytes} — valid only when it was sized exactly and is now exactly full.
     *
     * <p>The refusal is the point. A padded array handed to {@code setBytes} would store trailing zero bytes
     * in the column, and a blob with zeros appended still decodes, because {@code decode} reads the fields it
     * expects and stops. So the corruption would be silent: every version readable, every digest different,
     * discovered by a drift check months later. A buffer that was hinted rather than sized has to go through
     * {@link #toByteArray} and pay the copy.
     *
     * @throws IllegalStateException if the buffer is not exactly full
     */
    public byte[] array() {
        if (filled != bytes.length) {
            throw new IllegalStateException(
                    "array() hands over the buffer itself and so needs it exactly full: " + filled + " of "
                            + bytes.length + " bytes written. Size the buffer from VersionCodec.sizeOf, or use "
                            + "toByteArray() and pay the copy.");
        }
        return bytes;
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
