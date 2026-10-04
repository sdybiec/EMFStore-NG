package com.humanfactor.emf.repository.server.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.PersistenceException;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Phase 1 of ADR 0017: every element of a stored snapshot has a byte range, and the range is the element.
 *
 * <p>The index is what makes the rest of that ADR possible — a project answered from bytes, a digest that streams,
 * an {@code O(changed)} {@code sizeOf}, a copy-forward encode — and <b>every one of those rests on the spans
 * being exactly right</b>. A span one byte short still decodes, because the reader stops when it has read the
 * fields it expects; it just decodes a <em>different</em> element, or the same one with a truncated last feature.
 * That is the shape of damage this whole line of work keeps meeting: wrong bytes that parse.
 *
 * <p>So the central test is not "the index has the right size". It is: <b>read each element from its span alone,
 * and require it to be the element the eager decode produced, and require the span to be exactly consumed.</b>
 * Equality is by {@code WireCodec} canonical form, because {@code ModelElement} has no {@code equals} and because
 * the canonical form is the one answer to "are these the same element?" that {@code ProjectDigest} already uses.
 */
class SnapshotIndexTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    /** The canonical form of one element — the comparison {@code ProjectDigest} is built on. */
    private static String canonical(ModelElement element) {
        return Json.write(WireCodec.encodeElement(element));
    }

    /** An element of every shape the format has a branch for, so the spans are measured over the real width. */
    private static ModelElement rich(int i) {
        ModelElement e = ModelElement.create(id("element-" + i), "Track");
        e.setAttribute("title", "Track " + i + " éè中文 with a title long enough to matter");
        e.setAttribute("number", i);
        e.setAttribute("duration", 1234L + i);
        e.setAttribute("gain", -3.5 + i);
        e.setAttribute("explicit", i % 2 == 0);
        e.setAttribute("missing", null);
        e.setAttribute("nul", "before\u0000after");         // modified UTF-8's whole reason to exist
        e.setAttribute("astral", "sign 🎵 here");  // a surrogate pair, written as two three-byte forms
        e.references("release").add(id("release-" + (i / 10)));
        e.references("artists").add(id("artist-" + (i % 3)));
        e.mapValues("ratings").put("scott", MapValue.datatype(5));
        e.featureMap("mixed").add(FeatureMapEntry.datatype("note", "a note"));
        e.attributeValues("tags").add("rock");
        e.attributeValues("tags").add("live");
        return e;
    }

    /** A snapshot-bearing version whose change package is big enough that the walk has to get past it. */
    private static Version versionWith(int elements, int operations) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            project.addElement(rich(i));
        }
        List<AbstractOperation> ops = new ArrayList<>();
        for (int i = 0; i < operations; i++) {
            ops.add(new AttributeOperation(id("element-" + (i % Math.max(1, elements))), "title", null, "t" + i));
        }
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(ops, new LogMessage("scott", Instant.ofEpochSecond(1), "a commit")),
                Snapshot.restored(project, ProjectDigest.of(project)));
    }

    @Nested
    class Every_span_is_its_element {

        @Test
        void read_from_its_span_alone_each_element_is_the_one_the_decode_produced() throws IOException {
            Version version = versionWith(40, 120);
            byte[] blob = CODEC.encode("p", version);
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            Project eager = CODEC.decode("p", blob).snapshot().stateOwned();

            assertEquals(40, index.size(), "the index holds every element");
            for (ModelElementId elementId : eager.elementIds()) {
                int offset = index.offsetOf(elementId);
                int length = index.lengthOf(elementId);
                assertNotEquals(SnapshotIndex.ABSENT, offset, elementId + " has no span");
                assertEquals(canonical(eager.element(elementId)), canonical(fromSpan(blob, offset, length)),
                        elementId + " decoded from its span is not the element the decode produced");
            }
        }

        @Test
        void a_span_is_exactly_consumed_so_it_is_neither_short_nor_long() throws IOException {
            Version version = versionWith(20, 10);
            byte[] blob = CODEC.encode("p", version);
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            Project eager = CODEC.decode("p", blob).snapshot().stateOwned();

            for (ModelElementId elementId : eager.elementIds()) {
                int offset = index.offsetOf(elementId);
                int length = index.lengthOf(elementId);
                ByteArrayInputStream bytes = new ByteArrayInputStream(blob, offset, length);
                try (DataInputStream in = new DataInputStream(bytes)) {
                    BinaryVersionCodec.readElementAt(in);
                    assertEquals(0, bytes.available(),
                            elementId + "'s span has " + bytes.available() + " bytes left over, so it is too long");
                }
                // And one byte short does not read: the guard against a span that merely looks plausible.
                if (length > 1) {
                    assertThrows(IOException.class, () -> {
                        try (DataInputStream in = new DataInputStream(
                                new ByteArrayInputStream(blob, offset, length - 1))) {
                            BinaryVersionCodec.readElementAt(in);
                        }
                    }, elementId + " read from a span one byte short should not succeed");
                }
            }
        }

        @Test
        void the_spans_together_are_the_element_body() throws IOException {
            Version version = versionWith(30, 0);
            byte[] blob = CODEC.encode("p", version);
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            long total = 0;
            for (int slot = 0; slot < index.size(); slot++) {
                total += index.lengthAt(slot);
            }
            assertEquals(total, index.bodyLength(), "bodyLength is the sum of the spans");
            assertTrue(index.bodyLength() > 30 * 100, "thirty rich elements are not a few hundred bytes");
            assertTrue(index.bodyLength() < blob.length, "the element body is part of the blob, not all of it");
        }
    }

    @Nested
    class What_a_hash_index_has_to_get_right {

        /**
         * Two ids, one hash. {@code "Aa"} and {@code "BB"} is the textbook pair, and the point is that an index
         * which trusted the hash would answer one of them with the other's bytes — and those bytes decode.
         */
        @Test
        void two_ids_with_one_hash_are_told_apart() throws IOException {
            assertEquals("Aa".hashCode(), "BB".hashCode(), "the premise of this test");
            InMemoryProject project = new InMemoryProject();
            ModelElement aa = ModelElement.create(id("Aa"), "Alpha");
            aa.setAttribute("which", "Aa");
            ModelElement bb = ModelElement.create(id("BB"), "Beta");
            bb.setAttribute("which", "BB");
            project.addElement(aa);
            project.addElement(bb);
            byte[] blob = CODEC.encode("p", snapshotOf(project));
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);

            assertEquals(canonical(aa), canonical(fromSpan(blob, index.offsetOf(id("Aa")), index.lengthOf(id("Aa")))));
            assertEquals(canonical(bb), canonical(fromSpan(blob, index.offsetOf(id("BB")), index.lengthOf(id("BB")))));
        }

        /** An absent id whose hash collides with a present one must still be absent. */
        @Test
        void an_absent_id_that_collides_with_a_present_one_is_absent() throws IOException {
            InMemoryProject project = new InMemoryProject();
            project.addElement(ModelElement.create(id("Aa"), "Alpha"));
            byte[] blob = CODEC.encode("p", snapshotOf(project));
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);

            assertTrue(index.contains(id("Aa")));
            assertFalse(index.contains(id("BB")), "BB is not in this snapshot, whatever its hash says");
            assertEquals(SnapshotIndex.ABSENT, index.offsetOf(id("BB")));
        }

        /**
         * Ids whose hashes straddle zero, because the sort packs the hash into a long's high word and a sign
         * mistake there makes the search miss about half of everything.
         */
        @Test
        void ids_with_negative_hashes_are_found() throws IOException {
            InMemoryProject project = new InMemoryProject();
            List<ModelElementId> ids = new ArrayList<>();
            int negatives = 0;
            for (int i = 0; i < 400; i++) {
                ModelElementId each = id("id-" + i + "-" + (i * 7919));
                ids.add(each);
                if (each.hashCode() < 0) {
                    negatives++;
                }
                project.addElement(ModelElement.create(each, "T"));
            }
            assertTrue(negatives > 50, "only " + negatives + " of 400 ids hash negative; the test is not loaded");
            byte[] blob = CODEC.encode("p", snapshotOf(project));
            SnapshotIndex index = CODEC.indexSnapshot("p", blob);
            for (ModelElementId each : ids) {
                assertNotEquals(SnapshotIndex.ABSENT, index.offsetOf(each), each + " was not found");
            }
        }

        @Test
        void the_id_read_from_the_blob_is_the_id_the_stream_reads() throws IOException {
            for (String value : new String[] {
                    "plain", "", "\u0000", "before\u0000after", "éè", "中文",
                    "sign 🎵 here", "߿", "ࠀ", "x".repeat(1000)}) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (DataOutputStream out = new DataOutputStream(bytes)) {
                    out.writeUTF(value);
                }
                byte[] written = bytes.toByteArray();
                int length = ((written[0] & 0xFF) << 8) | (written[1] & 0xFF);
                assertEquals(value, ModifiedUtf8.decode(written, 2, length),
                        "the array reader disagrees with writeUTF for " + value.length() + " chars");
                try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(written))) {
                    assertEquals(in.readUTF(), ModifiedUtf8.decode(written, 2, length),
                            "the array reader disagrees with readUTF");
                }
            }
        }
    }

    @Nested
    class What_the_walk_must_not_do {

        @Test
        void a_version_with_no_snapshot_says_so_rather_than_looking_empty() {
            Version version = new Version(VersionId.of("v2"), "trunk", 2, VersionId.of("v1"), null,
                    new ChangePackage(List.of(), new LogMessage("scott", Instant.ofEpochSecond(2), "no snapshot")),
                    null);
            SnapshotIndex index = CODEC.indexSnapshot("p", CODEC.encode("p", version));
            assertFalse(index.hasSnapshot(), "this version stores no snapshot");
            assertEquals(0, index.size());
        }

        @Test
        void a_snapshot_of_an_empty_project_is_not_the_same_as_no_snapshot() {
            SnapshotIndex index =
                    CODEC.indexSnapshot("p", CODEC.encode("p", snapshotOf(new InMemoryProject())));
            assertTrue(index.hasSnapshot(), "there is a snapshot; it happens to hold nothing");
            assertEquals(0, index.size());
            assertEquals(0, index.bodyLength());
        }

        @Test
        void a_blob_that_is_not_ours_is_refused_rather_than_read_as_empty() {
            byte[] notOurs = new byte[] {(byte) 0xAC, (byte) 0xED, 0x00, 0x05};
            PersistenceException thrown =
                    assertThrows(PersistenceException.class, () -> CODEC.indexSnapshot("p", notOurs));
            assertTrue(thrown.getMessage().contains("not ours"), thrown.getMessage());
        }

        /**
         * The index must cost its arrays and not the project — the claim ADR 0017 §6's table now rests on.
         *
         * <p>Measured rather than asserted about: {@code footprint()} is three {@code int} arrays, and the figure
         * is compared against what the same snapshot costs as a graph. A map keyed by {@code ModelElementId}
         * would be several times this, which is why the index holds no ids.
         */
        @Test
        void the_index_costs_sixteen_bytes_an_element() {
            SnapshotIndex index = CODEC.indexSnapshot("p", CODEC.encode("p", versionWith(5_000, 0)));
            // Four int arrays: offset and length in blob order, and the hash/slot pair of the lookup. It was
            // three until a copy-forward encode needed blob order back -- see the class note on SnapshotIndex.
            assertEquals(16L * 5_000, index.footprint());
            assertTrue(index.footprint() < index.bodyLength() / 4,
                    "the index is " + index.footprint() + " bytes against an element body of " + index.bodyLength());
        }
    }

    // ---- helpers --------------------------------------------------------------------------------

    private static Version snapshotOf(Project project) {
        return new Version(VersionId.of("v1"), "trunk", 1, null, null,
                new ChangePackage(List.of(), new LogMessage("scott", Instant.ofEpochSecond(1), "share")),
                Snapshot.restored(project, ProjectDigest.of(project)));
    }

    private static ModelElement fromSpan(byte[] blob, int offset, int length) throws IOException {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob, offset, length))) {
            return BinaryVersionCodec.readElementAt(in);
        }
    }
}
