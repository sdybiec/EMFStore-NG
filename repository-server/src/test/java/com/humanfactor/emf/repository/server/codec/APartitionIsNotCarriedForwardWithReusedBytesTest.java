package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.partition.ContainmentFragmentingStrategy;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>An element whose bytes are copied forward still gets a freshly computed partition.</b> The second of the two
 * silent failure modes {@code docs/design/addressable-partition-membership.md} named — *"both silent, both
 * needing a guard rather than a comment"* — and the one that stayed a comment after the first was closed.
 *
 * <h2>The hazard, exactly</h2>
 *
 * ADR 0017's copy-forward writes an unchanged element's <b>bytes</b> straight from the base blob without decoding
 * it ({@code writeProject} takes that branch for every id where {@code unchangedFromBase}). {@code partitionRoot}
 * lives in the <em>index</em>, not in the element body, so it is not carried by that reuse — and the note's
 * observation is that **an element whose bytes did not change can still have moved partition**, because a
 * containment edge *elsewhere* moved it.
 *
 * <p>A track moved from one release to another is the whole case. The two releases' reference lists change; the
 * track's own bytes do not, because containment is recorded on the parent. So the track is copied forward
 * verbatim while its partition root changes from the old release to the new one. Any implementation that carried
 * partition entries forward alongside reused bytes would store the old root for it, and the result would be a
 * blob that is internally consistent, reads cleanly, and puts that element in the wrong partition's answer.
 *
 * <h2>Why this is a test and not an argument</h2>
 *
 * Four ledger entries carried this as reasoning — the assignment is computed over the whole snapshot by
 * {@code ContainmentFragmentingStrategy} rather than per element, so byte-level reuse cannot reach it. That is
 * correct and it is not a guard: nothing stopped a later optimisation from carrying entries forward for exactly
 * the elements whose bytes were reused, which is the tempting change and the one the note calls "wrong for
 * exactly the case partitioning exists for".
 *
 * <p><b>The anti-vacuity assertions are the point of the construction.</b> This proves the copy-forward path
 * applies to the moved element — that it is {@code unchangedFromBase} and that its bytes come out of the new blob
 * byte-identical to the base's — before asserting anything about its partition. Without that, a green here would
 * be compatible with copy-forward never having run.
 */
class APartitionIsNotCarriedForwardWithReusedBytesTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a move");
    private static final String FP = CurrentPartitioning.fingerprintOf("releases,contains", "releases");

    private static final ModelElementId CATALOGUE = id("catalogue");
    private static final ModelElementId R0 = id("release-0");
    private static final ModelElementId R1 = id("release-1");
    private static final ModelElementId TRACK = id("track");

    @Test
    void a_track_moved_between_releases_is_copied_forward_and_repartitioned() {
        // --- the base: the track lives in release-0 -----------------------------------------------------------
        byte[] base = CODEC.encodeFormat5("p", versionOf(before()), FP, rootsOf(before()));
        SnapshotIndex baseIndex = CODEC.indexSnapshot("p", base);
        assertEquals(R0, baseIndex.partitioningUnder(FP).orElseThrow().of(TRACK).orElseThrow(),
                "the fixture must start with the track in release-0, or the move proves nothing");

        // --- the move, through the lazy project the commit path encodes ---------------------------------------
        BlobBackedProject project =
                (BlobBackedProject) CODEC.lazySnapshot("p", base.clone()).orElseThrow().stateOwned();
        project.element(R0).references("contains").remove(TRACK);
        project.element(R1).references("contains").add(TRACK);

        // --- anti-vacuity: the copy-forward branch applies to the moved element itself ------------------------
        assertTrue(project.unchangedFromBase(TRACK),
                "the moved track must be unchanged-from-base, or this test is not about copy-forward at all. "
                        + "Containment is recorded on the parent, so moving a track rewrites the two releases "
                        + "and leaves the track's own bytes alone -- which is precisely why the hazard exists");
        assertFalse(project.unchangedFromBase(R0), "the releases were handed out and must be re-encoded");
        assertFalse(project.unchangedFromBase(R1));

        // --- encode as the commit path does: a fresh assignment over the whole snapshot -----------------------
        byte[] after = CODEC.encodeFormat5("p", versionOf(project), FP, rootsOf(project));
        SnapshotIndex afterIndex = CODEC.indexSnapshot("p", after);

        // The bytes really were reused -- observed, not inferred from unchangedFromBase.
        assertArrayEquals(elementBytes(baseIndex, TRACK), elementBytes(afterIndex, TRACK),
                "the track's bytes must come through the copy-forward branch verbatim; if they differ, the "
                        + "encoder decoded and rewrote it and this test is measuring the slow path");

        // --- and the partition moved anyway, which is the whole claim -----------------------------------------
        SnapshotIndex.Partitioning parts = afterIndex.partitioningUnder(FP).orElseThrow();
        assertEquals(R1, parts.of(TRACK).orElseThrow(),
                "the track's bytes were copied forward from a blob that recorded it in release-0, and its "
                        + "partition must still be release-1. An implementation that carried partition entries "
                        + "forward beside reused bytes would say release-0 here, and the blob would read "
                        + "cleanly while answering the wrong partition for this element");
        assertNotEquals(R0, parts.of(TRACK).orElseThrow());

        // Read from the other side too: release-1's partition holds the track, release-0's does not.
        assertTrue(Arrays.stream(parts.membersOf(parts.rootOf(R1))).anyMatch(s -> afterIndex.idAt(s).equals(TRACK)),
                "release-1's partition must contain the track");
        assertFalse(Arrays.stream(parts.membersOf(parts.rootOf(R0))).anyMatch(s -> afterIndex.idAt(s).equals(TRACK)),
                "and release-0's must not -- a membership answered from a stale entry would appear in both, "
                        + "which is the shape that makes a scoped read's result quietly wrong rather than empty");
    }

    /**
     * The same move with <b>no</b> partitioning supplied: the copy-forward path must not resurrect the base
     * blob's assignment. The base carries one and the re-encode does not, so an implementation that reused the
     * base's index alongside its bytes would produce a blob claiming a partitioning nobody computed.
     */
    @Test
    void a_copy_forward_encode_with_no_assignment_does_not_inherit_the_base_blobs() {
        byte[] base = CODEC.encodeFormat5("p", versionOf(before()), FP, rootsOf(before()));
        BlobBackedProject project =
                (BlobBackedProject) CODEC.lazySnapshot("p", base.clone()).orElseThrow().stateOwned();
        project.element(R0).references("contains").remove(TRACK);
        project.element(R1).references("contains").add(TRACK);
        assertTrue(project.unchangedFromBase(TRACK), "still the copy-forward case");

        SnapshotIndex after = CODEC.indexSnapshot("p", CODEC.encode("p", versionOf(project)));

        assertFalse(after.hasPartitions(),
                "the default write carries no assignment, and the base blob's must not leak through the reused "
                        + "bytes. A partitioning nobody computed is the one thing worse than none");
        assertTrue(after.partitioningUnder(FP).isEmpty());
        assertEquals(5, after.size(), "and the snapshot itself is intact across the copy-forward");
    }

    // ---- fixture --------------------------------------------------------------------------------------------

    /** catalogue → [release-0, release-1]; release-0 → [track]; release-1 → []; plus a track in release-1. */
    private static Project before() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(CATALOGUE, "Catalogue");
        project.addElement(catalogue);
        for (ModelElementId release : List.of(R0, R1)) {
            ModelElement element = ModelElement.create(release, "Release");
            project.addElement(element);
            catalogue.references("releases").add(release);
        }
        ModelElement track = ModelElement.create(TRACK, "Track");
        track.setAttribute("title", "a track");
        project.addElement(track);
        project.element(R0).references("contains").add(TRACK);

        // A second track that never moves, so release-1 is not empty in the base and the two partitions are
        // both non-trivial before and after.
        ModelElementId other = id("other");
        project.addElement(ModelElement.create(other, "Track"));
        project.element(R1).references("contains").add(other);
        return project;
    }

    /** What the commit path computes: a fresh partitioning of the whole snapshot, by element id. */
    private static Map<ModelElementId, ModelElementId> rootsOf(Project project) {
        Map<ModelElementId, ModelElementId> roots = new HashMap<>();
        for (Partition partition : new ContainmentFragmentingStrategy(
                ContainmentPolicy.of(Set.of("releases", "contains")), Set.of("releases")).partition(project)) {
            for (ModelElementId member : partition.members()) {
                roots.put(member, partition.root());
            }
        }
        return roots;
    }

    private static byte[] elementBytes(SnapshotIndex index, ModelElementId id) {
        int offset = index.offsetOf(id);
        int length = index.lengthOf(id);
        assertTrue(offset >= 0 && length > 0, "no element span for " + id);
        return Arrays.copyOfRange(index.blob(), offset, offset + length);
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static Version versionOf(Project project) {
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(project, ProjectDigest.of(project)));
    }
}
