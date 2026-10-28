package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Phase 1 of addressable partition membership: every reader understands FORMAT_5, and nothing writes it yet.</b>
 * Design: {@code docs/design/addressable-partition-membership.md}; the two-step order it follows is
 * {@code docs/design/version-format-migration.md}'s — teach the readers, then flip the write, in separate commits
 * so a fleet is readable in between.
 *
 * <p>What that makes testable here is exactly the read side: a FORMAT_5 blob indexes to a {@link SnapshotIndex}
 * that can answer which partition an element is in and which elements a partition holds, and every older blob
 * answers that it does not know. What it deliberately leaves untestable is the assignment's *correctness* — no
 * production path computes one yet, so the fixtures below declare partitions rather than deriving them.
 *
 * <h2>Three ways to have no partitioning, and they are not the same fact</h2>
 *
 * A FORMAT_4 blob has no field. A FORMAT_5 blob encoded with no declaration has the field and a {@code -1}
 * count. A FORMAT_5 blob whose entry count disagrees with its element count describes some other snapshot. All
 * three end as "no partitioning recorded", because none of them can say which partition an element is in — but
 * a reader that could not tell them apart would send someone looking for a migration in the second case and
 * hide a corrupt blob in the third.
 */
class Format5PartitionMembershipTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");
    private static final String FINGERPRINT = "containment=releases,contains;fragmenting=releases";

    /** Two partitions: {@code r0} holding e0..e2, {@code r1} holding e3..e4, in blob order. */
    private static Project twoPartitions() {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < 5; i++) {
            ModelElement element = ModelElement.create(ModelElementId.fromString("e" + i), "Node");
            element.setAttribute("name", "element-" + i);
            project.addElement(element);
        }
        return project;
    }

    private static Map<ModelElementId, ModelElementId> assignment() {
        Map<ModelElementId, ModelElementId> roots = new LinkedHashMap<>();
        roots.put(id("e0"), id("e0"));
        roots.put(id("e1"), id("e0"));
        roots.put(id("e2"), id("e0"));
        roots.put(id("e3"), id("e3"));
        roots.put(id("e4"), id("e3"));
        return roots;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static Version versionOf(Project project) {
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(project, ProjectDigest.of(project)));
    }

    /** The exact bytes the golden fixture locks: one fixture, one declared assignment, one fingerprint. */
    static byte[] goldenFixtureBytes() {
        return CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment());
    }

    // ---- the read side, which is all of phase 1 -------------------------------------------------------------

    @Test
    void a_format5_blob_says_which_partition_each_element_is_in() {
        byte[] blob = CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment());
        SnapshotIndex index = CODEC.indexSnapshot("p", blob);

        assertTrue(index.hasPartitions());
        assertEquals(FINGERPRINT, index.partitioningFingerprint().orElseThrow());
        assertEquals(5, index.size());

        // Named by the root's id rather than by an ordinal: the array is self-describing, which is why there is
        // no side table in the format to keep in step with the blob.
        SnapshotIndex.Partitioning parts = index.partitioningUnder(FINGERPRINT).orElseThrow();
        assertEquals(id("e0"), parts.of(id("e1")).orElseThrow());
        assertEquals(id("e0"), parts.of(id("e0")).orElseThrow());
        assertEquals(id("e3"), parts.of(id("e4")).orElseThrow());

        // Co-residency is equality of two entries, which is the only predicate a scoped read needs.
        assertEquals(parts.rootOf(id("e1")), parts.rootOf(id("e2")));
        assertFalse(parts.rootOf(id("e2")) == parts.rootOf(id("e3")));
    }

    @Test
    void a_partition_is_answered_by_its_own_size_and_not_the_projects() {
        byte[] blob = CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment());
        SnapshotIndex index = CODEC.indexSnapshot("p", blob);

        SnapshotIndex.Partitioning parts = index.partitioningUnder(FINGERPRINT).orElseThrow();
        assertEquals(2, parts.count());

        int[] first = parts.membersOf(parts.rootOf(id("e0")));
        int[] second = parts.membersOf(parts.rootOf(id("e3")));
        assertEquals(3, first.length);
        assertEquals(2, second.length);

        // Blob order inside a partition, which the derived view's packed sort preserves on purpose: a caller
        // reading a partition reads the blob forwards rather than seeking about in it.
        assertArrayEquals(new int[] {0, 1, 2}, first);
        assertArrayEquals(new int[] {3, 4}, second);
        assertEquals(id("e2"), index.idAt(first[2]));

        // Disjoint and covering, read back out of the index rather than asserted of the fixture.
        assertEquals(index.size(), first.length + second.length);
    }

    @Test
    void the_partition_view_is_derived_once_and_costs_nothing_until_it_is_asked_for() {
        byte[] blob = CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment());
        SnapshotIndex index = CODEC.indexSnapshot("p", blob);

        assertEquals(0, index.partitionViewFootprint(),
                "the partition-ordered view is derived on demand; an index nobody has asked a partition "
                        + "question of must not be paying for one");

        SnapshotIndex.Partitioning parts = index.partitioningUnder(FINGERPRINT).orElseThrow();
        parts.membersOf(parts.rootOf(id("e0")));
        long afterFirst = index.partitionViewFootprint();
        assertTrue(afterFirst > 0);

        parts.membersOf(parts.rootOf(id("e3")));
        assertEquals(afterFirst, index.partitionViewFootprint(), "derived once, not per question");
    }

    @Test
    void the_fifth_array_is_a_quarter_more_index_and_only_when_there_is_one() {
        byte[] withPartitions = CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment());
        byte[] without = CODEC.encode("p", versionOf(twoPartitions()));

        SnapshotIndex five = CODEC.indexSnapshot("p", withPartitions);
        SnapshotIndex four = CODEC.indexSnapshot("p", without);

        assertEquals(16L * 5, four.footprint(), "four int arrays, as SnapshotIndexTest pins");
        assertEquals(20L * 5, five.footprint(), "five when the blob records a partitioning");
        assertEquals(four.footprint() / 4, five.footprint() - four.footprint(),
                "the fifth array is exactly a quarter of a four-array index -- the measured +4 bytes an element");
    }

    // ---- the three ways to have none ------------------------------------------------------------------------

    @Test
    void a_format4_blob_answers_that_it_does_not_know() {
        SnapshotIndex index = CODEC.indexSnapshot("p", CODEC.encode("p", versionOf(twoPartitions())));

        assertFalse(index.hasPartitions());
        assertTrue(index.partitioningUnder(FINGERPRINT).isEmpty());
        assertTrue(index.partitioningFingerprint().isEmpty());
        assertFalse(index.partitioningIsStaleUnder(FINGERPRINT),
                "absent is not stale -- a FORMAT_4 blob never claimed a declaration, so there is nothing to "
                        + "be out of date with and nothing a re-partition would fix");

        // And it still reads as it always did: a format bump that disturbed the rest would be the failure the
        // golden fixtures exist to catch.
        assertEquals(5, index.size());
        assertEquals(id("e0"), index.idAt(0));
    }

    @Test
    void a_format5_blob_encoded_under_no_declaration_is_a_different_fact_with_the_same_answer() {
        byte[] blob = CODEC.encodeFormat5("p", versionOf(twoPartitions()), null, null);
        SnapshotIndex index = CODEC.indexSnapshot("p", blob);

        assertFalse(index.hasPartitions(), "the field is present and says -1; there is nothing to answer with");
        assertTrue(index.partitioningUnder(FINGERPRINT).isEmpty());
        assertFalse(index.partitioningIsStaleUnder(FINGERPRINT),
                "encoded under no declaration is absent rather than stale, same as a FORMAT_4 blob");
        assertEquals(5, index.size(), "and the snapshot itself is untouched by the absence");

        // It is a FORMAT_5 blob, which is the part that differs from the case above: the bytes carry the field.
        assertEquals(5, blob[2], "the format byte must say 5 even when the declaration was empty");
    }

    @Test
    void a_partitioning_that_does_not_fit_the_snapshot_is_dropped_rather_than_trusted() {
        // Four entries for a five-element snapshot: a blob describing some other project's slots. Trusting it
        // would answer partitionOf for four elements against the wrong roots and leave the fifth absent, which
        // reads as a working index with one gap rather than as a corrupt one.
        Map<ModelElementId, ModelElementId> shortAssignment = new HashMap<>(assignment());
        byte[] blob = CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, shortAssignment);
        SnapshotIndex honest = CODEC.indexSnapshot("p", blob);
        assertTrue(honest.hasPartitions(), "the fixture itself must be well-formed, or the next part proves nothing");

        SnapshotIndex truncated = new SnapshotIndexProbe().withEntryCount(blob, 4);
        assertFalse(truncated.hasPartitions(),
                "an entry count that disagrees with the element count describes a different snapshot");
        assertTrue(truncated.partitioningUnder(FINGERPRINT).isEmpty());
        assertEquals(5, truncated.size(), "the snapshot is still readable; only the partitioning is refused");
    }

    /** Rewrites a FORMAT_5 blob's entry count, to build the one case no encoder of ours can produce. */
    private static final class SnapshotIndexProbe {

        SnapshotIndex withEntryCount(byte[] format5Blob, int entries) {
            byte[] copy = format5Blob.clone();
            int at = entryCountOffset(copy);
            copy[at] = (byte) (entries >>> 24);
            copy[at + 1] = (byte) (entries >>> 16);
            copy[at + 2] = (byte) (entries >>> 8);
            copy[at + 3] = (byte) entries;
            return new BinaryVersionCodec().indexSnapshot("p", reChecksum(copy));
        }

        /** The count sits immediately before the first entry, and entry 0 of this fixture is slot 0. */
        private int entryCountOffset(byte[] blob) {
            // Found by searching for the fingerprint string the writer put directly in front of it: a modified
            // UTF-8 length-prefixed value, so the count begins right after its bytes.
            byte[] needle = FINGERPRINT.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            for (int i = 0; i + needle.length <= blob.length; i++) {
                boolean hit = true;
                for (int j = 0; j < needle.length && hit; j++) {
                    hit = blob[i + j] == needle[j];
                }
                if (hit) {
                    return i + needle.length;
                }
            }
            throw new AssertionError("the fingerprint is not in the blob, so the entry count cannot be located");
        }

        private byte[] reChecksum(byte[] blob) {
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(blob, 0, blob.length - 4);
            long value = crc.getValue();
            blob[blob.length - 4] = (byte) (value >>> 24);
            blob[blob.length - 3] = (byte) (value >>> 16);
            blob[blob.length - 2] = (byte) (value >>> 8);
            blob[blob.length - 1] = (byte) value;
            return blob;
        }
    }

    // ---- the format lock ------------------------------------------------------------------------------------

    /**
     * The FORMAT_5 encode lock, in the shape the other four goldens use: the checked-in blob decodes to the
     * canonical version <b>and</b> the writer reproduces it byte for byte.
     *
     * <p>It lives here rather than beside the other golden tests because {@code encodeFormat5} is
     * package-private to this package — which is the same fact as it not being the default write. When step 2
     * flips the write, this lock moves next to the others and loses its special case.
     *
     * <p>The lock covers the two new fields and not merely the format byte: the fingerprint is a real string
     * and the entries are a real two-partition assignment, so a change to either encoding fails here naming
     * the compatibility surface, rather than turning every stored partitioning into a silent mismatch.
     */
    @Test
    void the_format5_golden_blob_is_stable() {
        byte[] golden = goldenBytes("/golden/version-format-5-partitioned.b64");
        assertEquals(5, golden[2], "the golden must be the format it claims to lock");
        assertArrayEquals(golden, goldenFixtureBytes(),
                "the FORMAT_5 writer no longer reproduces the checked-in golden. An accidental wire change "
                        + "breaks here and forces a conscious decision, which is the PROD-01 guarantee the "
                        + "other four goldens carry");

        // And it is readable as a partitioning, not just as bytes -- a golden that round-tripped the framing
        // and lost the assignment would lock the wrong half of the format.
        SnapshotIndex index = CODEC.indexSnapshot("p", golden);
        assertTrue(index.hasPartitions());
        assertEquals(FINGERPRINT, index.partitioningFingerprint().orElseThrow());
        SnapshotIndex.Partitioning parts = index.partitioningUnder(FINGERPRINT).orElseThrow();
        assertEquals(2, parts.count());
        assertEquals(id("e0"), parts.of(id("e2")).orElseThrow());
    }

    private static byte[] goldenBytes(String resource) {
        try (java.io.InputStream in = Format5PartitionMembershipTest.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AssertionError("missing golden fixture " + resource);
            }
            String base64 = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
            return java.util.Base64.getDecoder().decode(base64);
        } catch (java.io.IOException e) {
            throw new AssertionError("cannot read " + resource, e);
        }
    }

    // ---- and the default write, which phase 2 flipped -------------------------------------------------------

    /**
     * <b>The default write is FORMAT_5, and it carries the field without filling it.</b> This method is phase 1's
     * inverted: it asserted that {@code encode} still stamped FORMAT_4, because flipping the write in that
     * commit would have let a node write a blob a lagging node could not read. Phase 2 is that flip, so the
     * assertion is now the other one — and it failed when the flip landed, which is what a guard on a write
     * format is for.
     *
     * <p>What it pins is the half that is easy to get casually wrong: an ordinary {@code encode} produces a
     * FORMAT_5 blob whose partitioning says <em>no declaration</em>, and a reader sees that as "no
     * partitioning" rather than as an error or an empty partition. The codec cannot compute an assignment —
     * it has no view of a project's declaration — so every blob written by the default path is in this state
     * until a caller that knows it is storing a new snapshot supplies one.
     */
    @Test
    void the_default_write_is_format5_and_carries_no_declaration() {
        byte[] blob = CODEC.encode("p", versionOf(twoPartitions()));
        assertEquals('V', blob[0]);
        assertEquals('C', blob[1]);
        assertEquals(5, blob[2], "phase 2 flipped the default write; FORMAT_4 is decode-only from here");

        SnapshotIndex index = CODEC.indexSnapshot("p", blob);
        assertFalse(index.hasPartitions(),
                "the default write carries the field and says nothing in it -- a blob that claimed a "
                        + "partitioning the codec never computed would be worse than one that claims none");
        assertTrue(index.partitioningFingerprint().isEmpty());
        assertTrue(index.partitioningUnder(FINGERPRINT).isEmpty());
        assertEquals(5, index.size(), "and the snapshot itself is written exactly as it was");
    }

    /** The contrast that makes the previous test meaningful: the same version, encoded with an assignment. */
    @Test
    void the_assignment_carrying_writer_is_the_one_that_fills_it() {
        SnapshotIndex plain = CODEC.indexSnapshot("p", CODEC.encode("p", versionOf(twoPartitions())));
        SnapshotIndex partitioned = CODEC.indexSnapshot("p",
                CODEC.encodeFormat5("p", versionOf(twoPartitions()), FINGERPRINT, assignment()));

        assertEquals(5, CODEC.encode("p", versionOf(twoPartitions()))[2]);
        assertFalse(plain.hasPartitions());
        assertTrue(partitioned.hasPartitions());
        assertEquals(2, partitioned.partitioningUnder(FINGERPRINT).orElseThrow().count());
        assertTrue(plain.partitioningUnder(FINGERPRINT).isEmpty());

        // Same format, same snapshot, different answer to one question -- which is the whole shape of phase 2:
        // the format is in place everywhere and the assignment is supplied where someone can supply it.
        assertEquals(plain.size(), partitioned.size());
    }
}
