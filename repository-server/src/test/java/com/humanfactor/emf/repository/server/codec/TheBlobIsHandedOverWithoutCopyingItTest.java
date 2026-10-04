package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@link BlobBuffer} holds the bytes the encode wrote, and grows correctly when it has to (D-216, D-219).
 *
 * <h2>What this is guarding, and what it turned out not to guard</h2>
 *
 * <p>{@code encode} grew a {@link ByteArrayOutputStream} by doubling — every growth copying everything written
 * so far — and then returned {@code toByteArray()}, an exact second copy. Measured on a 746,447-byte blob, that
 * is <b>8.1× the blob's own size in allocation</b>, of which 2.8× is the two copies. {@code BlobBuffer}
 * replaces it with one buffer, sized up front.
 *
 * <p><b>This class was the whole of D-216's evidence, and it was not enough.</b> It compares bytes and counts
 * growths against a {@code ByteArrayOutputStream}, in memory, and it never starts a database — so it had
 * nothing to say about the part of D-216 that mattered: handing the buffer to {@code setBinaryStream} rather
 * than {@code setBytes}. On a {@code BYTEA} column H2 answers a stream by spooling it to LOB storage and
 * reading the whole LOB back, which cost a client's import 4.1–4.7× the blob in allocation and a store three
 * times the blob on disk. {@code TheBlobGoesInAsAnArrayTest} is the test that was missing; it runs against real
 * H2 and it holds both arms against each other.
 *
 * <p>What is left here is still worth having, and it is now scoped to what it can actually see: <b>the bytes
 * the buffer holds are the bytes the encode wrote</b>, at every size and every mix of writes, and the growth
 * path is correct when a caller does not know the size up front. A faster encode that writes a different blob
 * is a corrupt repository, which is why the byte-for-byte arm comes first and always did.
 */
class TheBlobIsHandedOverWithoutCopyingItTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "blob");

    /**
     * Byte-for-byte what {@code encode} produces, at every size.
     *
     * <p>The decisive test. {@code insertVersion} no longer calls {@code encode}; if these two ever diverge,
     * every blob written from now on differs from every blob written before, and the format is a compatibility
     * surface.
     */
    @Test
    void theBytesAreTheSameBytes() throws IOException {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        for (int elements : new int[] {0, 1, 2, 17, 500, 5_000}) {
            Version version = versionOf(elements);
            byte[] viaEncode = codec.encode("library", version);

            // Every hint from far too small to far too large, because the hint decides how many times the
            // buffer grows and a growth is where a copy could go wrong.
            for (int hint : new int[] {1, 64, 1_000, viaEncode.length - 1, viaEncode.length,
                    viaEncode.length + 1, viaEncode.length * 2}) {
                BlobBuffer buffer = new BlobBuffer(Math.max(1, hint));
                codec.encodeTo(buffer, "library", version);
                assertEquals(viaEncode.length, buffer.size(),
                    "the buffer holds a different number of bytes from encode at " + elements
                        + " elements with a hint of " + hint);
                assertArrayEquals(viaEncode, buffer.toByteArray(),
                    "the bytes differ from encode's at " + elements + " elements with a hint of " + hint
                        + ", so this blob would not be the blob every other writer produces");
                assertArrayEquals(viaEncode, drain(buffer.asInputStream(), buffer.size()),
                    "asInputStream does not carry the bytes the buffer holds at "
                        + elements + " elements with a hint of " + hint);
            }
        }
    }

    /**
     * {@code sizeOf} is exact, not an estimate.
     *
     * <p>{@code CachingPersistenceProvider} weighs every entry with it, so a size that disagreed with the blob
     * would quietly corrupt the cache's eviction arithmetic — it would be wrong in a way that shows up as
     * memory, which is the symptom this whole line of work has been chasing. It is exact by construction
     * because it is the same writer counting into a sink that keeps nothing; this says so out loud.
     */
    @Test
    void theSizeIsTheBlobsSize() throws IOException {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        for (int elements : new int[] {0, 1, 2, 17, 500, 5_000}) {
            Version version = versionOf(elements);
            assertEquals(codec.encode("library", version).length, codec.sizeOf("library", version),
                "sizeOf disagrees with the blob it describes at " + elements + " elements");
        }
    }

    /**
     * The buffer behaves exactly as a {@link ByteArrayOutputStream} under a scripted mix of writes.
     *
     * <p>Differential rather than asserted shape by shape: the two write methods, at lengths around the growth
     * boundary, in an order a seeded script chooses. A buffer that was right for whole-array writes and wrong
     * for single bytes would pass a test written by hand and fail here.
     */
    @Test
    void itMatchesAByteArrayOutputStreamForAnyMixOfWrites() {
        for (int hint : new int[] {1, 2, 7, 64, 1_000}) {
            Random script = new Random(hint * 31L);
            BlobBuffer ours = new BlobBuffer(hint);
            ByteArrayOutputStream theirs = new ByteArrayOutputStream(hint);
            for (int op = 0; op < 2_000; op++) {
                if (script.nextBoolean()) {
                    int b = script.nextInt(256);
                    ours.write(b);
                    theirs.write(b);
                } else {
                    byte[] chunk = new byte[script.nextInt(300)];
                    script.nextBytes(chunk);
                    int offset = chunk.length == 0 ? 0 : script.nextInt(chunk.length);
                    int length = chunk.length == 0 ? 0 : script.nextInt(chunk.length - offset + 1);
                    ours.write(chunk, offset, length);
                    theirs.write(chunk, offset, length);
                }
            }
            assertEquals(theirs.size(), ours.size(), "sizes diverged with a hint of " + hint);
            assertArrayEquals(theirs.toByteArray(), ours.toByteArray(),
                "contents diverged with a hint of " + hint);
        }
    }

    /**
     * A hint that is wrong in either direction still produces the right blob, and the buffer grows rather than
     * truncating.
     *
     * <p>The hint comes from the last blob written to the store, so on the first commit after a start it is a
     * default, and on a project whose size jumps it is short. Truncating would be silent corruption.
     */
    @Test
    void aWrongHintCostsAGrowthAndNothingElse() throws IOException {
        BinaryVersionCodec codec = new BinaryVersionCodec();
        Version version = versionOf(1_000);
        byte[] expected = codec.encode("library", version);

        BlobBuffer tiny = new BlobBuffer(1);
        codec.encodeTo(tiny, "library", version);
        BlobBuffer huge = new BlobBuffer(expected.length * 4);
        codec.encodeTo(huge, "library", version);

        assertArrayEquals(expected, tiny.toByteArray(), "a hint of one byte truncated or corrupted the blob");
        assertArrayEquals(expected, huge.toByteArray(), "an oversized hint changed the blob");
        assertTrue(expected.length > 1, "the fixture is too small for this test to mean anything");
    }

    private static Version versionOf(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("b" + i), "Book");
            e.setAttribute("title", "Title " + i);
            e.setAttribute("pages", i);
            project.addElement(e);
        }
        return new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(project, "sha256:x"));
    }

    private static byte[] drain(InputStream in, int expected) throws IOException {
        List<Byte> read = new ArrayList<>();
        int b;
        while ((b = in.read()) != -1) {
            read.add((byte) b);
            if (read.size() > expected) {
                throw new IllegalStateException("the stream yielded more bytes than the buffer holds");
            }
        }
        byte[] out = new byte[read.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = read.get(i);
        }
        return out;
    }
}
