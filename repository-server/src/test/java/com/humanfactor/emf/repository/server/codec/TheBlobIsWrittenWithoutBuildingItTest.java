package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * {@code encodeTo} writes the same bytes as {@code encode}, and writes them once (D-210).
 *
 * <p>Two claims, and the whole fix rests on both. If the bytes differ, every blob this build writes becomes
 * unreadable by the one before it — a silent data-format break, which is the worst failure available here. If
 * the bytes are the same but still go through an array of the whole project, nothing was fixed and the import
 * dies in the same place.
 *
 * <h2>Why this is not just "assert they are equal"</h2>
 *
 * <p>Equality is cheap to satisfy wrongly: {@code encodeTo} could simply call {@code encode} and write the
 * result, which is exactly what the interface's default does and exactly what this change exists to avoid. So
 * the second claim is asserted on its own terms — by counting what the stream is asked to do. A single-pass
 * encoder writes each byte of the blob once and never seeks back; building an array first and writing it is one
 * giant {@code write(byte[], int, int)} of the whole thing, which {@code OneByteAtMost} refuses.
 */
class TheBlobIsWrittenWithoutBuildingItTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /**
     * A version whose snapshot has {@code elements} elements, so the blob grows with the library the way a real
     * one does.
     */
    private static Version versionWith(int elements) {
        InMemoryProject project = new InMemoryProject();
        List<AbstractOperation> ops = new ArrayList<>();
        for (int i = 0; i < elements; i++) {
            ModelElement e = ModelElement.create(id("e" + i), "Track");
            e.setAttribute("title", "Track number " + i + " of a release with a long enough name to matter");
            project.addElement(e);
            ops.add(new AttributeOperation(id("e" + i), "title", null,
                    "Track number " + i + " of a release with a long enough name to matter"));
        }
        return new Version(VersionId.of("v1"), "main", 1, null, null,
                new ChangePackage(ops, new LogMessage("al", Instant.ofEpochSecond(1), "m")),
                Snapshot.of(project));
    }

    /** Accepts no single write larger than {@code limit}, and counts the bytes and the calls. */
    private static final class OneByteAtMost extends OutputStream {
        private final int limit;
        private final ByteArrayOutputStream kept = new ByteArrayOutputStream();
        private long calls;
        private int largest;

        OneByteAtMost(int limit) {
            this.limit = limit;
        }

        @Override
        public void write(int b) {
            calls++;
            largest = Math.max(largest, 1);
            kept.write(b);
        }

        @Override
        public void write(byte[] from, int offset, int length) {
            calls++;
            largest = Math.max(largest, length);
            if (length > limit) {
                throw new AssertionError(
                        "one write of " + length + " bytes, which means the blob was built before it was"
                                + " written; the limit is " + limit);
            }
            kept.write(from, offset, length);
        }

        byte[] written() {
            return kept.toByteArray();
        }
    }

    @Nested
    class The_bytes {

        /**
         * Identical for every size, which is what lets this ship with no format bump and no re-encode.
         *
         * <p>Several sizes rather than one because the two paths differ in how the checksum is produced — one
         * over a finished array, one accumulated as the bytes go past — and a CRC32 that was accidentally taken
         * over the wrong range could still agree on a short blob by luck.
         */
        @Test
        void are_the_same_whichever_way_the_codec_is_asked() throws IOException {
            BinaryVersionCodec codec = new BinaryVersionCodec();
            for (int elements : new int[] {0, 1, 2, 17, 500}) {
                Version version = versionWith(elements);
                byte[] viaArray = codec.encode("library", version);
                ByteArrayOutputStream streamed = new ByteArrayOutputStream();
                codec.encodeTo(streamed, "library", version);
                assertArrayEquals(viaArray, streamed.toByteArray(),
                        "encode and encodeTo disagree at " + elements + " elements");
            }
        }

        /** And they decode back to the same version, which is the claim a reader actually depends on. */
        @Test
        void and_decode_back_through_the_unchanged_read_path() throws IOException {
            BinaryVersionCodec codec = new BinaryVersionCodec();
            Version version = versionWith(200);
            ByteArrayOutputStream streamed = new ByteArrayOutputStream();
            codec.encodeTo(streamed, "library", version);
            Version back = codec.decode("library", streamed.toByteArray());
            assertEquals(version.id(), back.id());
            assertEquals(version.branch(), back.branch());
            int counted = 0;
            for (ModelElementId ignored : back.snapshot().state().elementIds()) {
                counted++;
            }
            assertEquals(200, counted, "the snapshot's elements did not survive the round trip");
        }

        /**
         * A corrupted byte is still caught, so the trailer is a checksum and not four bytes that look like one.
         *
         * <p>The CRC moved from being computed over a finished array to being accumulated as the bytes pass. A
         * wrapper that was wired to checksum nothing — {@code CheckedOutputStream} over the wrong stream, say —
         * would write four zero-ish bytes and every test above would still pass.
         */
        @Test
        void and_a_flipped_bit_is_still_refused() throws IOException {
            BinaryVersionCodec codec = new BinaryVersionCodec();
            ByteArrayOutputStream streamed = new ByteArrayOutputStream();
            codec.encodeTo(streamed, "library", versionWith(50));
            byte[] blob = streamed.toByteArray();
            blob[blob.length / 2] ^= 0x40;
            boolean refused = false;
            try {
                codec.decode("library", blob);
            } catch (RuntimeException corrupt) {
                refused = true;
            }
            assertTrue(refused, "a flipped bit in the body was not caught by the trailer");
        }
    }

    @Nested
    class And_it_writes_them_once {

        /**
         * No single write bigger than a buffer, which is what "did not build the array" means observably.
         *
         * <p>64 KiB is {@code DataOutputStream}'s own largest single write here and far below a 500-element
         * blob. The default implementation on {@code VersionCodec} — {@code out.write(encode(...))} — writes the
         * whole blob in one call and fails this; so does any future version of {@code encodeTo} that quietly
         * goes back to building an array. That is the regression this guards.
         */
        @Test
        void so_no_write_carries_the_whole_blob() throws IOException {
            BinaryVersionCodec codec = new BinaryVersionCodec();
            Version version = versionWith(500);
            int whole = codec.encode("library", version).length;
            assertTrue(whole > 65536,
                    "the fixture must be bigger than the limit or this test proves nothing: " + whole);

            OneByteAtMost sink = new OneByteAtMost(65536);
            codec.encodeTo(sink, "library", version);
            assertArrayEquals(codec.encode("library", version), sink.written());
            assertTrue(sink.calls > 1, "a single write is the array being handed over whole");
            assertTrue(sink.largest <= 65536, "largest single write was " + sink.largest);
        }

        /**
         * And the default on the interface does <em>not</em>, which is the control for the test above.
         *
         * <p>Without this, "no write carries the whole blob" could be passing because of something about the
         * sink rather than because of the codec. The default is the behaviour being replaced, so it must fail
         * the same assertion.
         */
        @Test
        void where_the_interface_default_would_have_handed_it_over_whole() {
            Version version = versionWith(500);
            VersionCodec unstreamed = new VersionCodec() {
                private final BinaryVersionCodec real = new BinaryVersionCodec();

                @Override
                public byte[] encode(String projectId, Version v) {
                    return real.encode(projectId, v);
                }

                @Override
                public Version decode(String projectId, byte[] data) {
                    return real.decode(projectId, data);
                }
            };

            OneByteAtMost sink = new OneByteAtMost(65536);
            AssertionError refused = null;
            try {
                unstreamed.encodeTo(sink, "library", version);
            } catch (AssertionError expected) {
                refused = expected;
            } catch (IOException e) {
                throw new AssertionError(e);
            }
            assertTrue(refused != null && refused.getMessage().contains("built before it was written"),
                    "the interface default should write the blob in one call, and the sink should say so");
        }
    }
}
