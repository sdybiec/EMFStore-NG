package com.humanfactor.emf.repository.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.transport.WireCodec;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the desktop pending log reads back after its file is damaged in the ways a power loss damages files.
 *
 * <p>A length prefix caught a record that came back <em>short</em>. These are the cases it could not catch, and the
 * one it caught and then defeated:
 * <ul>
 *   <li>a record of the right length whose body came back as <b>zeros</b> — what a filesystem leaves when it commits
 *       a file's size before its data. It used to decode as an operation;</li>
 *   <li>a corrupt record in the <b>middle</b>, with intact ones after it — possible under group-commit, where none of
 *       them was fsynced. A later operation can depend on an earlier one, so nothing after the gap is replayed;</li>
 *   <li>a <b>torn tail followed by a new append</b>. The append used to go to the file's end, behind the torn bytes,
 *       and recovery — which stops at the tear — never reached it.</li>
 * </ul>
 * And a log written <b>before</b> records carried checksums is still read, and can still be appended to.
 */
class ACorruptRecordEndsThePendingLogTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    private static AbstractOperation edit(String title) {
        return new AttributeOperation(BOOK, "title", null, title);
    }

    private static List<AbstractOperation> titles(String... titles) {
        return Arrays.stream(titles).map(ACorruptRecordEndsThePendingLogTest::edit).toList();
    }

    private static List<AbstractOperation> written(Path file, String... titles) throws IOException {
        try (DurablePendingLog log = new DurablePendingLog(file)) {
            for (String title : titles) {
                log.append(edit(title));
            }
        }
        return titles(titles);
    }

    private static List<AbstractOperation> readBack(Path file) throws IOException {
        try (DurablePendingLog log = new DurablePendingLog(file)) {
            return log.readAll();
        }
    }

    /** Where each record starts, in a log of checksummed records with no stamp. */
    private static int[] recordStarts(byte[] bytes, int count) {
        int[] starts = new int[count];
        int pos = 0;
        for (int i = 0; i < count; i++) {
            starts[i] = pos;
            pos += 3 * Integer.BYTES + ByteBuffer.wrap(bytes, pos + Integer.BYTES, Integer.BYTES).getInt();
        }
        return starts;
    }

    @Test
    void aLastRecordWhoseBodyCameBackAsZerosIsDropped(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("pending.log");
        written(file, "a", "b", "c");
        byte[] bytes = Files.readAllBytes(file);
        int last = recordStarts(bytes, 3)[2];
        Arrays.fill(bytes, last + 3 * Integer.BYTES, bytes.length, (byte) 0); // the size landed; the data did not
        Files.write(file, bytes);

        assertEquals(titles("a", "b"), readBack(file));
    }

    @Test
    void aCorruptRecordInTheMiddleEndsTheLogThere(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("pending.log");
        written(file, "a", "b", "c");
        byte[] bytes = Files.readAllBytes(file);
        int middle = recordStarts(bytes, 3)[1];
        bytes[middle + 3 * Integer.BYTES] ^= 0x01; // one flipped bit in the body of "b"
        Files.write(file, bytes);

        assertEquals(titles("a"), readBack(file), "c is intact, and must not be replayed without b before it");
    }

    @Test
    void anAppendAfterATornTailIsReadBack(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("pending.log");
        written(file, "a", "b");
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer torn = DurablePendingLog.frame(WireCodec.encodeOpBinary(edit("torn")));
        byte[] tail = Arrays.copyOf(torn.array(), torn.limit() / 2); // the head of a record, and half its body
        byte[] damaged = Arrays.copyOf(bytes, bytes.length + tail.length);
        System.arraycopy(tail, 0, damaged, bytes.length, tail.length);
        Files.write(file, damaged);

        written(file, "c");

        assertEquals(titles("a", "b", "c"), readBack(file));
    }

    @Test
    void aLogWrittenBeforeChecksumsIsReadAndAppendedTo(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("pending.log");
        ByteBuffer legacy = ByteBuffer.allocate(1024);
        for (String title : List.of("a", "b")) {
            byte[] body = WireCodec.encodeOpBinary(edit(title));
            legacy.putInt(body.length).put(body); // the pre-checksum framing: [len][body]
        }
        Files.write(file, Arrays.copyOf(legacy.array(), legacy.position()));

        written(file, "c");

        assertEquals(titles("a", "b", "c"), readBack(file));
    }
}
