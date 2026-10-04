package com.humanfactor.emf.repository.server.codec;

/**
 * Reads one {@code DataOutput.writeUTF} string straight out of a byte array.
 *
 * <p>Exists for {@link SnapshotIndex}, which verifies a candidate element by comparing the id written at an
 * offset against the id asked for. Going through a {@code DataInputStream} over a {@code ByteArrayInputStream}
 * would do the same thing and allocate two streams per lookup, on the hottest path a lazy project has.
 *
 * <p><b>This is a second reader of one small piece of the format, and that is a risk this codec elsewhere
 * refuses.</b> It is taken here because the piece is a JDK format rather than ours — {@code writeUTF}'s encoding
 * is specified by {@code DataInput} and cannot drift with this file — and because
 * {@code SnapshotIndexTest.the_id_read_from_the_blob_is_the_id_the_stream_reads} holds this against
 * {@code DataInputStream.readUTF} over the same bytes for every string shape it can build, including the three
 * cases that are the whole reason modified UTF-8 is not UTF-8: a NUL, a character above the BMP, and a
 * three-byte character.
 */
final class ModifiedUtf8 {

    private ModifiedUtf8() {
    }

    /** Decodes {@code length} bytes of modified UTF-8 starting at {@code from}. */
    static String decode(byte[] bytes, int from, int length) {
        char[] out = new char[length];
        int written = 0;
        int at = from;
        int end = from + length;
        while (at < end) {
            int first = bytes[at] & 0xFF;
            if (first < 0x80) {
                out[written++] = (char) first;
                at++;
            } else if ((first & 0xE0) == 0xC0) {
                if (at + 1 >= end) {
                    throw new IllegalStateException("truncated two-byte sequence at " + at);
                }
                out[written++] = (char) (((first & 0x1F) << 6) | (bytes[at + 1] & 0x3F));
                at += 2;
            } else if ((first & 0xF0) == 0xE0) {
                if (at + 2 >= end) {
                    throw new IllegalStateException("truncated three-byte sequence at " + at);
                }
                out[written++] = (char) (((first & 0x0F) << 12)
                        | ((bytes[at + 1] & 0x3F) << 6)
                        | (bytes[at + 2] & 0x3F));
                at += 3;
            } else {
                // Modified UTF-8 has no four-byte form: a supplementary character is written as two three-byte
                // surrogates, which the branch above already handles. Anything here is not writeUTF's output.
                throw new IllegalStateException(
                        "byte " + Integer.toHexString(first) + " at " + at + " is not modified UTF-8");
            }
        }
        return new String(out, 0, written);
    }
}
