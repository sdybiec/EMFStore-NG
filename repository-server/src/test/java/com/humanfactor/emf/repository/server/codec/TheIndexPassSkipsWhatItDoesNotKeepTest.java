package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The index pass skips exactly what a decode would have read (ADR 0017 phase 9).
 *
 * <h2>Why this is the test that matters</h2>
 *
 * <p>Phase 9 made the span walk cheap by giving every leaf reader a {@code keep} arm: when it is false the
 * reader advances past the value instead of building it. One traversal, so the field order and the block framing
 * cannot drift — but the <em>distances</em> can. A skip that consumes one byte too few shifts every span after
 * it, and the failure is not a crash: the index would describe byte ranges that happen to decode to something,
 * and a lazy project would serve the wrong element for an id.
 *
 * <p>So the claim under test is arithmetic, not behaviour: each span the pass records must be the span a decode
 * of the same blob would walk. It is checked at the two levels where it can go wrong — the string framing that
 * every other skip is built on, and whole elements carrying every block the format has.
 *
 * <p>The awkward string shapes are the same ones {@code SnapshotIndexTest} uses against {@code readUTF}, and
 * they are the point: a NUL, a character above the BMP written as two three-byte surrogates, and a three-byte
 * character are where "the length in bytes" and "the length in chars" part company. A skip that trusted the
 * char count would pass every ASCII test and corrupt a library with one accented title in it.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheIndexPassSkipsWhatItDoesNotKeepTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");

    /** Every shape where modified UTF-8 is not UTF-8, plus the ordinary and the long. */
    private static final String[] SHAPES = {
            "plain", "", "\u0000", "before\u0000after", "éè", "中文",
            "sign 🎵 here", "߿", "ࠀ", "x".repeat(1000)};

    @Nested
    class The_string_skip {

        /**
         * Advances exactly as far as {@code readUTF} would, for every shape.
         *
         * <p>Checked through the index rather than against the private reader: an element whose id is the shape
         * gets a span, and the span's length is the only observable the skip controls. Two elements, so a short
         * or long skip on the first moves the second's offset and the assertion sees it.
         */
        @Test
        void leaves_the_stream_where_the_reader_would_for_every_string_shape() {
            for (String shape : SHAPES) {
                InMemoryProject project = new InMemoryProject();
                project.addElement(withEverything("first", shape));
                project.addElement(withEverything("second", shape));
                byte[] blob = CODEC.encode("p", snapshotOf(project));

                SnapshotIndex index = CODEC.indexSnapshot("p", blob);
                Project decoded = CODEC.decode("p", blob).snapshot().state();

                assertEquals(2, index.size(), "both elements should have a span for shape " + describe(shape));
                for (int slot = 0; slot < index.size(); slot++) {
                    ModelElementId id = index.idAt(slot);
                    assertEquals(decoded.element(id), elementAt(blob, index, slot),
                            "the span of " + id + " does not decode to its element, for an id and values of "
                                    + describe(shape));
                }
            }
        }
    }

    @Nested
    class The_element_skip {

        /** Over every block the format has, because a block skipped wrongly is a span wrong from there on. */
        @Test
        void walks_every_block_an_element_can_carry() {
            InMemoryProject project = new InMemoryProject();
            project.addElement(withEverything("rich", "中文\u0000x"));
            project.addElement(ModelElement.create(ModelElementId.fromString("bare"), "Track"));
            project.addElement(withEverything("rich2", "plain"));
            byte[] blob = CODEC.encode("p", snapshotOf(project));

            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            Project decoded = CODEC.decode("p", blob).snapshot().state();

            assertEquals(3, index.size());
            for (int slot = 0; slot < index.size(); slot++) {
                ModelElementId id = index.idAt(slot);
                assertEquals(decoded.element(id), elementAt(blob, index, slot), "the span of " + id);
            }
        }

        /**
         * And a change package in front of the snapshot does not shift the spans.
         *
         * <p>The operations are skipped by the same mechanism, and they come <em>before</em> the elements — so a
         * skip that is wrong by a byte there moves every element in the snapshot. The package here carries a
         * create (which nests whole elements inside an operation), a composite (which nests operations) and
         * attribute edits with awkward values.
         */
        @Test
        void and_the_operations_in_front_of_it_leave_the_elements_where_they_are() {
            InMemoryProject project = new InMemoryProject();
            project.addElement(withEverything("a", "中文"));
            project.addElement(withEverything("b", "\u0000"));

            List<AbstractOperation> ops = new ArrayList<>();
            ops.add(new AttributeOperation(ModelElementId.fromString("a"), "title", "éè", "sign 🎵 here"));
            ops.add(new CreateDeleteOperation(withEverything("created", "ࠀ"), false));
            ops.add(new CompositeOperation(
                    List.of(new AttributeOperation(ModelElementId.fromString("b"), "title", null, "x")),
                    ModelElementId.fromString("b")));
            Version version = new Version(VersionId.of("v0"), "trunk", 0, null, null,
                    new ChangePackage(ops, LOG), Snapshot.restored(project, null));
            byte[] blob = CODEC.encode("p", version);

            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            Project decoded = CODEC.decode("p", blob).snapshot().state();

            assertEquals(2, index.size());
            for (int slot = 0; slot < index.size(); slot++) {
                ModelElementId id = index.idAt(slot);
                assertEquals(decoded.element(id), elementAt(blob, index, slot),
                        "the span of " + id + " moved, so an operation was skipped by the wrong distance");
            }
        }
    }

    @Nested
    class A_blob_whose_body_is_short {

        /**
         * Is refused by the trailer checksum, before a single span is built.
         *
         * <p>Written to test something else, and worth keeping for what it found. The intent was to make a skip
         * fall short and see it named; a truncated blob never gets that far, because {@code FORMAT_2} onwards
         * carries a CRC32 of the body and the mismatch is noticed before the walk starts.
         *
         * <p>That is the better defence, and it is <em>why</em> the walk may trust the lengths it skips by — so
         * this test now pins the ordering: a blob whose body does not match its checksum produces an error and
         * not an index. {@code skipFully}'s own check is documented as an assertion about this invariant rather
         * than as a path a test can reach, which is the honest description of it.
         */
        @Test
        void is_refused_before_a_single_span_is_built() {
            InMemoryProject project = new InMemoryProject();
            project.addElement(withEverything("first", "x".repeat(400)));
            project.addElement(withEverything("second", "y".repeat(400)));
            byte[] blob = CODEC.encode("p", snapshotOf(project));

            byte[] cut = java.util.Arrays.copyOf(blob, blob.length - 300);
            Throwable refused = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> CODEC.indexSnapshot("p", cut),
                    "a blob that stops in the middle of a value must not produce an index");

            String trail = trailOf(refused);
            assertTrue(trail.contains("checksum"),
                    "a truncated body is caught by the trailer, which is what lets the walk trust its "
                            + "lengths: " + trail);
        }

        private String trailOf(Throwable t) {
            StringBuilder trail = new StringBuilder();
            for (Throwable at = t; at != null; at = at.getCause()) {
                trail.append(at.getClass().getSimpleName()).append(": ").append(at.getMessage()).append(" | ");
            }
            return trail.toString();
        }
    }

    @Nested
    class The_id_hash_read_from_the_blob {

        /**
         * Is the hash the decoded id would have given, for every shape.
         *
         * <p>Phase 9 stopped decoding an id to hash it. The only thing that matters about a hash function in an
         * index is that it is <em>the same</em> hash function, so this holds the byte version against the String
         * one — including the non-ASCII shapes, where the byte version deliberately falls back to decoding.
         */
        @Test
        void agrees_with_the_string_it_did_not_build() throws IOException {
            for (String shape : SHAPES) {
                byte[] written = utf(shape);
                int length = ((written[0] & 0xFF) << 8) | (written[1] & 0xFF);

                assertEquals(ModifiedUtf8.decode(written, 2, length).hashCode(),
                        ModifiedUtf8.hashOf(written, 2, length),
                        "the byte hash disagrees with the String hash for " + describe(shape));
                assertEquals(shape.hashCode(), ModifiedUtf8.hashOf(written, 2, length),
                        "and with the original String's own hash for " + describe(shape));
            }
        }

        /** And it is a hash of the id, not of a constant: two different ids must not collide here. */
        @Test
        void and_is_not_the_same_number_for_every_id() throws IOException {
            byte[] one = utf("e1");
            byte[] two = utf("e2");
            assertNotEquals(ModifiedUtf8.hashOf(one, 2, ((one[0] & 0xFF) << 8) | (one[1] & 0xFF)),
                    ModifiedUtf8.hashOf(two, 2, ((two[0] & 0xFF) << 8) | (two[1] & 0xFF)),
                    "a hash that ignored its input would make every lookup a linear scan that still passed");
        }
    }

    // ---- helpers ---------------------------------------------------------------

    /** The element at a slot, decoded from the bytes the index points at and nothing else. */
    private static ModelElement elementAt(byte[] blob, SnapshotIndex index, int slot) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(
                blob, index.offsetAt(slot), index.lengthAt(slot)))) {
            ModelElement element = BinaryVersionCodec.readElementAt(in);
            assertTrue(in.read() < 0, "the span is longer than the element it describes");
            return element;
        } catch (IOException e) {
            throw new AssertionError("the span of slot " + slot + " does not decode", e);
        }
    }

    /** An element carrying one of every block the format has, with {@code shape} woven through its strings. */
    private static ModelElement withEverything(String id, String shape) {
        ModelElement e = ModelElement.create(ModelElementId.fromString(id + shape), "Track" + shape);
        e.setAttribute("title" + shape, shape);
        e.setAttribute("count", 7);
        e.setAttribute("flag", true);
        // An "escaped" value: anything the format has no tag for is Java-serialized behind a length, and its
        // skip arm has to jump the payload and not the length. Without one of these in the fixture, a mutant
        // that skipped four bytes too many went undetected -- which is how this line came to be here.
        e.setAttribute("price", new java.math.BigDecimal("12.34"));
        e.references("tracks").add(ModelElementId.fromString("target" + shape));
        e.mapValues("byKey").put(shape, MapValue.datatype(shape));
        e.featureMap("mixed").add(new FeatureMapEntry("member" + shape, MapValue.datatype(shape)));
        e.attributeValues("genres").add(shape);
        return e;
    }

    private static Version snapshotOf(Project state) {
        return new Version(VersionId.of("v0"), "trunk", 0, null, null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(state, null));
    }

    private static byte[] utf(String value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(value);
        }
        return bytes.toByteArray();
    }

    /** A failure message that names the shape rather than printing bytes a terminal will mangle. */
    private static String describe(String shape) {
        return shape.isEmpty() ? "the empty string"
                : shape.length() + " chars / " + utf8Length(shape) + " bytes";
    }

    private static int utf8Length(String s) {
        try {
            return utf(s).length - 2;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

}
