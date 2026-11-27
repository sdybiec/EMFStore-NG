package com.humanfactor.emf.repository.transport;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The two buffers under the binary checkout keep the {@code InputStream} and {@code OutputStream} contracts, byte
 * by byte, across their own edges.
 *
 * <p>{@link ABinaryCheckoutCrossesEveryBufferEdgeTest} holds whole checkouts. It cannot hold these: the codec calls the
 * single-byte methods only for its tags and markers, which are small values and rarely fall on a buffer's last byte,
 * so a single-byte read that returned a signed byte, or a single-byte write that wrapped without draining, passed
 * every checkout it made (Sonoteca D-1026).
 */
class TheCheckoutBuffersKeepEveryByteTest {

    private static final int BUFFER = 1 << 16;

    @Test
    void singleBytesWrittenAcrossTheBufferArriveInOrder() throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        byte[] expected = everyByteValue(3 * BUFFER + 5);

        try (WireCodec.UnlockedBufferedOutput out = new WireCodec.UnlockedBufferedOutput(sink)) {
            for (byte b : expected) {
                out.write(b);
            }
        }

        assertArrayEquals(expected, sink.toByteArray());
    }

    @Test
    void singleAndArrayWritesMixedArriveInOrder() throws IOException {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        byte[] expected = everyByteValue(5 * BUFFER + 123);

        try (WireCodec.UnlockedBufferedOutput out = new WireCodec.UnlockedBufferedOutput(sink)) {
            int i = 0;
            int step = 1;
            while (i < expected.length) {
                int n = Math.min(step, expected.length - i);
                if (n == 1) {
                    out.write(expected[i]);
                } else {
                    out.write(expected, i, n);
                }
                i += n;
                step = step * 3 % (BUFFER + 7) + 1; // lengths below, at and above the buffer's
            }
        }

        assertArrayEquals(expected, sink.toByteArray());
    }

    @Test
    void singleBytesReadAcrossTheBufferAreEveryValueUnsignedThenTheEnd() throws IOException {
        byte[] source = everyByteValue(2 * BUFFER + 9);
        WireCodec.UnlockedBufferedInput in = new WireCodec.UnlockedBufferedInput(new ByteArrayInputStream(source));

        for (int i = 0; i < source.length; i++) {
            assertEquals(source[i] & 0xff, in.read(), "byte " + i);
        }
        assertEquals(-1, in.read(), "the end of the source, and not a byte");
        assertEquals(-1, in.read(new byte[8], 0, 8));
    }

    @Test
    void arrayReadsOfEveryLengthReadTheSourceExactly() throws IOException {
        byte[] source = everyByteValue(4 * BUFFER + 77);
        WireCodec.UnlockedBufferedInput in = new WireCodec.UnlockedBufferedInput(new ByteArrayInputStream(source));
        ByteArrayOutputStream read = new ByteArrayOutputStream();

        byte[] chunk = new byte[2 * BUFFER];
        int step = 1;
        for (int n; (n = in.read(chunk, 0, step)) != -1; step = step * 5 % (2 * BUFFER) + 1) {
            read.write(chunk, 0, n);
        }

        assertArrayEquals(source, read.toByteArray());
    }

    private static byte[] everyByteValue(int length) {
        byte[] b = new byte[length];
        for (int i = 0; i < length; i++) {
            b[i] = (byte) (i * 7 + i / 256);
        }
        return b;
    }
}
