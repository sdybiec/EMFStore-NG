package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@link UnlockedByteArrayInput} answers every call the version codec makes as {@link ByteArrayInputStream} does,
 * over the same slice (Sonoteca D-1028).
 *
 * <p>It replaced {@code ByteArrayInputStream} under the codec only to drop the monitor every call takes. So the
 * claim is that nothing else changed, and the test is the two side by side: the same slices, the same sequence of
 * {@code read()}, {@code read(byte[], int, int)} and {@code skip}, and the same answer from each, to the end of the
 * slice and past it.
 */
class TheUnlockedByteSliceReadsAsByteArrayInputStreamDoesTest {

    @Test
    void every_read_and_skip_answers_alike_over_many_slices() throws IOException {
        Random random = new Random(20_261_127L);
        byte[] data = new byte[4096];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) (i * 31 + i / 7); // every byte value, the negative ones included
        }
        for (int slice = 0; slice < 500; slice++) {
            int offset = random.nextInt(data.length);
            int length = random.nextInt(data.length); // often past the array's end, which both must clip
            InputStream expected = new ByteArrayInputStream(data, offset, length);
            InputStream actual = new UnlockedByteArrayInput(data, offset, length);
            for (int step = 0; step < 60; step++) {
                String at = "slice " + offset + "+" + length + ", step " + step;
                switch (random.nextInt(3)) {
                    case 0 -> assertEquals(expected.read(), actual.read(), at + ": read()");
                    case 1 -> {
                        int len = random.nextInt(300);
                        int off = random.nextInt(8);
                        byte[] a = new byte[off + len + 3];
                        byte[] b = new byte[off + len + 3];
                        assertEquals(expected.read(a, off, len), actual.read(b, off, len), at + ": read(b, off, len)");
                        assertEquals(Arrays.toString(a), Arrays.toString(b), at + ": the bytes read");
                    }
                    default -> {
                        long n = random.nextInt(400) - 20; // a negative skip too, which skips nothing
                        assertEquals(expected.skip(n), actual.skip(n), at + ": skip(" + n + ")");
                    }
                }
            }
        }
    }

    @Test
    void a_slice_read_to_its_end_says_so_and_goes_on_saying_so() {
        UnlockedByteArrayInput in = new UnlockedByteArrayInput(new byte[] {1, -1, 3}, 1, 1);

        assertEquals(255, in.read(), "the one byte of the slice, unsigned");
        assertEquals(-1, in.read());
        assertEquals(-1, in.read(new byte[4], 0, 4));
        assertEquals(0, in.skip(10));
    }
}
