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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A partitioning computed under one declaration is not readable under another.</b> The gap
 * {@code docs/design/addressable-partition-membership.md} carried from the day FORMAT_5 became readable and four
 * ledger entries named as the next correctness gap ahead of the next feature: the fingerprint was written, and
 * nothing compared it to anything.
 *
 * <h2>Why it had to be closed before the first reader rather than after</h2>
 *
 * Until now every caller of the membership accessors was a test. That is exactly the moment to make the hazard
 * unreachable, because the failure it produces is the silent kind — a stale assignment is <em>internally
 * consistent</em>. Every id resolves, every partition is disjoint and covering, the blob is not corrupt, and the
 * only thing wrong is that the cut it records is not the cut the project declares today. A partition-scoped read
 * over it returns a confidently wrong subset of the project, and no later check in this system would notice: a
 * subset is what a scoped read is supposed to return.
 *
 * <p>So membership now lives behind {@link SnapshotIndex#partitioningUnder(String)} and the comparison is the
 * only door. The handle's existence is the proof the declaration agreed — the same shape as
 * {@link CurrentPartitioning}'s write-side scope, where the guard is <em>where</em> you can get the answer
 * rather than a condition someone has to remember.
 */
class AStaleAssignmentIsRefusedTest {

    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");

    /** What the catalogue was partitioned under when the snapshot was written. */
    private static final String WHEN_WRITTEN = CurrentPartitioning.fingerprintOf("releases,contains", "releases");

    /** And what the project declares now — `contains` has started to cut as well. */
    private static final String TODAY = CurrentPartitioning.fingerprintOf("releases,contains", "releases,contains");

    @Test
    void the_declaration_it_was_written_under_reads_it() {
        SnapshotIndex index = stored();

        SnapshotIndex.Partitioning parts = index.partitioningUnder(WHEN_WRITTEN).orElseThrow(
                () -> new AssertionError("the declaration it was written under must read it, or nothing can"));
        assertEquals(2, parts.count());
        assertEquals(id("e0"), parts.of(id("e1")).orElseThrow());
        assertEquals(WHEN_WRITTEN, parts.fingerprint());
    }

    /** The whole point. A cut that has moved makes the stored membership unreadable, not differently readable. */
    @Test
    void a_declaration_that_has_moved_since_gets_no_membership_at_all() {
        SnapshotIndex index = stored();

        assertTrue(index.partitioningUnder(TODAY).isEmpty(),
                "this snapshot was partitioned when only `releases` cut, and the project now says `contains` "
                        + "cuts too -- so its partitions are the wrong shape. Answering them would hand a "
                        + "scoped read a subset that looks exactly like a correct one");

        // And the snapshot itself is untouched: refusing the partitioning is not refusing the version.
        assertEquals(5, index.size());
        assertEquals(id("e0"), index.idAt(0));
    }

    /**
     * <b>Stale and absent reach a reader as the same empty optional, and they are not the same condition.</b>
     * Absent means this project never declared a cut; stale means its declaration changed and its stored
     * snapshots still carry the old one, which is a project owed a re-partition. A fallback that cannot tell them
     * apart is how a feature turns itself off without anyone noticing.
     */
    @Test
    void stale_is_distinguishable_from_absent_because_only_one_of_them_is_owed_a_repartition() {
        SnapshotIndex stale = stored();
        assertTrue(stale.hasPartitions(), "it does carry one");
        assertTrue(stale.partitioningIsStaleUnder(TODAY));
        assertFalse(stale.partitioningIsStaleUnder(WHEN_WRITTEN), "under its own declaration it is current");

        SnapshotIndex absent = CODEC.indexSnapshot("p",
                CODEC.encodeFormat5("p", versionOf(twoPartitions()), null, null));
        assertFalse(absent.hasPartitions());
        assertFalse(absent.partitioningIsStaleUnder(TODAY),
                "a snapshot that never claimed a declaration cannot be out of date with one, and no "
                        + "re-partition would change what it says");
        assertTrue(absent.partitioningUnder(TODAY).isEmpty(), "but both reach a reader as empty");
    }

    /**
     * A reader that does not know its declaration must not be handed a membership. Passing {@code null} is the
     * shape that would otherwise mean "match anything", which is the stale read wearing a different hat.
     */
    @Test
    void a_caller_with_no_declaration_is_refused_rather_than_defaulted() {
        SnapshotIndex index = stored();
        assertThrows(NullPointerException.class, () -> index.partitioningUnder(null));
        assertThrows(NullPointerException.class, () -> index.partitioningIsStaleUnder(null));
    }

    /**
     * The fingerprint is of the declaration's <em>content</em>, so republishing the same features in another
     * order is not a new declaration and must not invalidate stored assignments. Asserted here rather than only
     * in the writer's tests, because it is the reader that pays for a false mismatch: every snapshot would read
     * as stale and every scoped read would fall back, with nothing failing.
     */
    @Test
    void a_reordered_declaration_is_the_same_declaration() {
        SnapshotIndex index = stored();

        String reordered = CurrentPartitioning.fingerprintOf("contains,releases", "releases");
        assertEquals(WHEN_WRITTEN, reordered, "order-insensitive by construction");
        assertTrue(index.partitioningUnder(reordered).isPresent());

        // Blank-tolerant too, for the same reason: a trailing comma from a client's string join is not a cut.
        assertEquals(WHEN_WRITTEN, CurrentPartitioning.fingerprintOf("releases, contains,", "releases,"));
    }

    /** And a declaration differing only in its fragmenting half is a different declaration. */
    @Test
    void the_two_halves_are_both_in_the_fingerprint() {
        assertFalse(CurrentPartitioning.fingerprintOf("a,b", "a")
                .equals(CurrentPartitioning.fingerprintOf("a,b", "b")),
                "which half cuts changes the partitioning, so it has to change the fingerprint");
        assertFalse(CurrentPartitioning.fingerprintOf("a,b", "a")
                .equals(CurrentPartitioning.fingerprintOf("a,b,c", "a")),
                "and so does the containment half: it decides what a partition holds together");
    }

    /**
     * <b>An assignment computed by an earlier walk is stale under the very same declaration.</b> Walk 1 read
     * references only, so it put a library's feature-map books in partitions of their own; walk 2 puts them in the
     * library's. Its fingerprint carried no walk, and is spelled here as it was stored, because that literal is
     * what every snapshot written before {@link CurrentPartitioning#WALK} carries. If it still matched, those
     * snapshots would serve the old cut as current.
     */
    @Test
    void an_assignment_from_an_earlier_walk_is_stale_under_the_same_declaration() {
        String walkOne = "c=contains,releases;f=releases";
        SnapshotIndex index = CODEC.indexSnapshot("p",
                CODEC.encodeFormat5("p", versionOf(twoPartitions()), walkOne, assignment()));
        String now = CurrentPartitioning.fingerprintOf("contains,releases", "releases");

        assertTrue(index.partitioningUnder(now).isEmpty(), "a walk-1 cut was served as the current one");
        assertTrue(index.partitioningIsStaleUnder(now), "and it is owed a re-partition, not absent");
    }

    // ---- the fixture ----------------------------------------------------------------------------------------

    /** A FORMAT_5 blob carrying an assignment made under {@link #WHEN_WRITTEN}. */
    private static SnapshotIndex stored() {
        return CODEC.indexSnapshot("p",
                CODEC.encodeFormat5("p", versionOf(twoPartitions()), WHEN_WRITTEN, assignment()));
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static Project twoPartitions() {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < 5; i++) {
            project.addElement(ModelElement.create(id("e" + i), "Thing"));
        }
        return project;
    }

    /** e0 holds e1 and e2; e3 holds e4. */
    private static Map<ModelElementId, ModelElementId> assignment() {
        Map<ModelElementId, ModelElementId> roots = new HashMap<>();
        roots.put(id("e0"), id("e0"));
        roots.put(id("e1"), id("e0"));
        roots.put(id("e2"), id("e0"));
        roots.put(id("e3"), id("e3"));
        roots.put(id("e4"), id("e3"));
        return roots;
    }

    private static Version versionOf(Project project) {
        return new Version(VersionId.of("v1"), "trunk", 1, VersionId.of("v0"), null,
                new ChangePackage(List.of(), LOG), Snapshot.restored(project, ProjectDigest.of(project)));
    }
}
