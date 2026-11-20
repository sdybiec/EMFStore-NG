package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.codec.SnapshotIndex;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The commit path computes a partition assignment; nothing else does.</b> The last piece of step 1 of
 * {@code docs/design/partition-scoped-reads.md} — the format has carried a partitioning since FORMAT_5 and
 * until now nothing filled it in.
 *
 * <h2>Where the assignment comes from, and why only here</h2>
 *
 * The declaration reaches the server the way the containment policy already did: the client publishes it,
 * opaquely, because the server cannot ask a metamodel which references are containment or which of them cut.
 * `setContainment` was half of that and `setFragmenting` is the other half. With both,
 * {@code JdbcPersistenceProvider.insertVersion} builds a `ContainmentFragmentingStrategy`, partitions the
 * snapshot it is about to write, and opens a {@code CurrentPartitioning} scope around <em>both</em>
 * {@code sizeOf} and {@code encodeTo}.
 *
 * <p><b>Only `insertVersion`</b>, and two findings say so independently. Phase 2 found that two of this class's
 * {@code encode} call sites re-encode a <em>decoded historical version</em>, where a freshly computed assignment
 * would apply today's declaration to a snapshot written under another. The measurement then found those same
 * call sites are the expensive ones — 2.13× the encode against 0.41× here. The rule is enforced by where a scope
 * is opened, so a migration writes no partitioning because it never enters one, not because it tests a flag.
 *
 * <h2>What is asserted</h2>
 *
 * The blob on disk, read back through the index. Not the return value of anything — a store that computed a
 * perfect assignment and wrote it nowhere would satisfy every in-memory assertion available.
 */
class PartitionsAreAssignedAtCommitTest {

    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");
    private static final BinaryVersionCodec CODEC = new BinaryVersionCodec();
    private static final String P = "lib";

    /** A catalogue of three releases, each owning two tracks: four partitions once `releases` fragments. */
    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(id("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < 3; r++) {
            ModelElementId releaseId = id("release-" + r);
            ModelElement release = ModelElement.create(releaseId, "Release");
            project.addElement(release);
            catalogue.references("releases").add(releaseId);
            for (int t = 0; t < 2; t++) {
                ModelElementId trackId = id("r" + r + "-t" + t);
                project.addElement(ModelElement.create(trackId, "Track"));
                release.references("contains").add(trackId);
            }
        }
        return project;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @Test
    void a_commit_after_the_declaration_stores_the_partitioning() throws Exception {
        JdbcDataSource ds = freshDb("assigned");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        VersioningEngine engine = new VersioningEngine(provider, 1); // snapshot every version
        engine.share(P, catalogue(), LOG);
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");

        engine.commit(P, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "a track")), LOG), LOG);

        SnapshotIndex index = indexOf(ds, "v1");
        assertTrue(index.hasPartitions(), "the project declared both halves before this commit, so its "
                + "snapshot carries a partitioning -- the assertion nothing in this repository could make "
                + "until the commit path was wired");
        assertEquals("c=contains,releases;f=releases;w=2", index.partitioningFingerprint().orElseThrow(),
                "the fingerprint is of the declaration, order-insensitive, so a reordered publish is not a "
                        + "new declaration");

        // Reached through the project's OWN current declaration, asked of the provider rather than spelled
        // here: this is the end-to-end shape a real reader has, and it is the assertion that the write side and
        // the read side agree on one string.
        SnapshotIndex.Partitioning parts = index
                .partitioningUnder(provider.declarationFingerprint(P).orElseThrow()).orElseThrow();

        // The partitioning itself, read off the stored blob: a release with its two tracks, the catalogue
        // alone, four partitions in all.
        assertEquals(4, parts.count());
        assertEquals(id("release-0"), parts.of(id("r0-t1")).orElseThrow());
        assertEquals(id("release-2"), parts.of(id("r2-t0")).orElseThrow());
        assertEquals(id("catalogue"), parts.of(id("catalogue")).orElseThrow());
        assertEquals(3, parts.membersOf(parts.rootOf(id("release-1"))).length,
                "a release and its two tracks");
    }

    /**
     * <b>A commit that moves an element across the cut re-partitions it.</b> The commit-path half of
     * {@code APartitionIsNotCarriedForwardWithReusedBytesTest}: that one proves the codec recomputes a partition
     * for an element whose bytes are copied forward, this one proves the production path does it for a real
     * change package.
     *
     * <p>Moving a track rewrites the two releases' reference lists and not the track's own bytes, because
     * containment is recorded on the parent. So the track is exactly the element a copy-forward encode reuses
     * and exactly the element whose partition has moved.
     *
     * <p><b>What this cannot say:</b> whether the copy-forward branch actually fired here. That depends on
     * whether the engine handed {@code insertVersion} a byte-backed snapshot, which is not observable from
     * outside, so the codec-level test is the one that pins the interaction. This asserts the outcome the
     * production path must produce either way.
     */
    @Test
    void a_commit_that_moves_an_element_across_the_cut_stores_its_new_partition() throws Exception {
        JdbcDataSource ds = freshDb("moved");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        VersioningEngine engine = new VersioningEngine(provider, 1);
        engine.share(P, catalogue(), LOG);
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");

        // v1 with the track where it started, so the move is a change and not the initial placement.
        engine.commit(P, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "a track")), LOG), LOG);
        assertEquals(id("release-0"),
                partitioningOf(ds, provider, "v1").of(id("r0-t0")).orElseThrow(),
                "the fixture must start with the track in release-0, or the move proves nothing");

        // v2: move r0-t0 from release-0 to release-1. Two reference edits, neither of them on the track.
        engine.commit(P, new ChangePackage(List.of(
                new MultiReferenceOperation(id("release-0"), "contains", false, 0, List.of(id("r0-t0"))),
                new MultiReferenceOperation(id("release-1"), "contains", true, 0, List.of(id("r0-t0")))),
                LOG), LOG);

        SnapshotIndex.Partitioning parts = partitioningOf(ds, provider, "v2");
        assertEquals(id("release-1"), parts.of(id("r0-t0")).orElseThrow(),
                "the track moved, so its stored partition root must be release-1. An assignment carried "
                        + "forward from v1 beside the track's unchanged bytes would still say release-0, and "
                        + "nothing in the blob would look wrong");
        // A release is a member of its own partition, so these are the release plus its tracks.
        assertEquals(4, parts.membersOf(parts.rootOf(id("release-1"))).length,
                "release-1, its own two tracks, and the moved one");
        assertEquals(2, parts.membersOf(parts.rootOf(id("release-0"))).length,
                "and release-0 keeps itself and the one track it did not lose");
    }

    /** The stored blob's membership, under the project's own current declaration. */
    private static SnapshotIndex.Partitioning partitioningOf(
            JdbcDataSource ds, JdbcPersistenceProvider provider, String versionId) throws Exception {
        return indexOf(ds, versionId)
                .partitioningUnder(provider.declarationFingerprint(P).orElseThrow()).orElseThrow();
    }

    /**
     * <b>The root version never carries a partitioning, and that is the share flow's shape rather than a bug
     * here.</b> {@code RepositoryService.share} calls {@code engine.share(...)} — which creates the project and
     * writes v0 — and only then publishes the declaration, because the declaration is an {@code UPDATE} against
     * a project row that has to exist first.
     *
     * <p>So v0's snapshot is always written before any declaration exists. Harmless, because a partition-scoped
     * read reads a head rather than a root, and every later snapshot carries one. Asserted rather than left to
     * be discovered: someone reading "the commit path assigns partitions" would otherwise reasonably expect the
     * first one to.
     */
    @Test
    void the_root_version_carries_none_because_share_declares_after_writing_it() throws Exception {
        JdbcDataSource ds = freshDb("root");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        VersioningEngine engine = new VersioningEngine(provider, 1);

        // Exactly RepositoryService.share's order: share first, declare second.
        engine.share(P, catalogue(), LOG);
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");

        assertFalse(indexOf(ds, "v0").hasPartitions(),
                "v0 was written before the declaration reached the store, so it has none -- and it must not "
                        + "be back-filled, because a later declaration is not what v0 was partitioned under");
    }

    @Test
    void a_project_that_declared_nothing_stores_no_partitioning_rather_than_a_wrong_one() throws Exception {
        JdbcDataSource ds = freshDb("undeclared");
        new VersioningEngine(new JdbcPersistenceProvider(ds), 5).share(P, catalogue(), LOG);

        SnapshotIndex index = indexOf(ds, "v0");
        assertFalse(index.hasPartitions(),
                "a project shared before the declaration existed must store a FORMAT_5 blob with no "
                        + "partitioning. Guessing a cut would be worse than storing none: nothing downstream "
                        + "could tell a guessed assignment from a declared one");
        assertEquals(5, dataOf(ds, "v0")[2], "and it is still FORMAT_5 -- the field is there, saying nothing");
    }

    /** Half a declaration is not a declaration: both halves or none, because one half cannot name a cut. */
    @Test
    void containment_without_fragmenting_declares_no_cut_and_so_stores_nothing() throws Exception {
        JdbcDataSource ds = freshDb("halfdeclared");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        provider.setContainment(P, "releases,contains");
        new VersioningEngine(provider, 5).share(P, catalogue(), LOG);

        assertFalse(indexOf(ds, "v0").hasPartitions(),
                "containment alone says which edges hold a partition together and nothing about where one "
                        + "ends, so there is no assignment to compute -- one whole partition would be a "
                        + "statement the project never made");
    }

    /**
     * The negative that matters most: a format migration re-encodes a historical blob and must <b>not</b>
     * acquire an assignment, because it would be computed under today's declaration for a snapshot written
     * under whatever was declared then.
     */
    @Test
    void a_reencode_does_not_acquire_an_assignment_it_was_never_stored_with() throws Exception {
        JdbcDataSource ds = freshDb("reencoded");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        new VersioningEngine(provider, 5).share(P, catalogue(), LOG);   // shared with nothing declared
        assertFalse(indexOf(ds, "v0").hasPartitions());

        // Now the project declares a cut -- as it would after a metamodel change -- and a read re-encodes the
        // old row. The re-encode must carry the old row's answer forward, which is "no partitioning".
        provider.setContainment(P, "releases,contains");
        provider.setFragmenting(P, "releases");
        new JdbcPersistenceProvider(ds).withReencodeOnRead().version(P, com.humanfactor.emf.repository.version
                .VersionId.of("v0"));

        assertFalse(indexOf(ds, "v0").hasPartitions(),
                "the re-encode computed an assignment for a snapshot written before the declaration existed. "
                        + "It would be today's cut over yesterday's state, with a fingerprint saying it is "
                        + "current -- the one failure mode the scope-based rule exists to make unreachable");
    }

    // ---- the store ------------------------------------------------------------------------------------------

    /**
     * The stored blob's index, through the public path a resolve takes — {@code lazySnapshot}, then the
     * blob-backed project's own {@code base()}. Not the package-private index builder: a test that widened
     * production visibility to see a result would be asserting about a visibility change.
     */
    private static SnapshotIndex indexOf(JdbcDataSource ds, String versionId) throws Exception {
        return ((BlobBackedProject) CODEC.lazySnapshot(P, dataOf(ds, versionId)).orElseThrow().stateOwned())
                .base();
    }

    private static byte[] dataOf(JdbcDataSource ds, String versionId) throws Exception {
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT data FROM versions WHERE project = ? AND id = ?")) {
            ps.setString(1, P);
            ps.setString(2, versionId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "no row for " + versionId);
                return rs.getBytes(1);
            }
        }
    }

    private static JdbcDataSource freshDb(String tag) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:partition-" + tag + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }
}
