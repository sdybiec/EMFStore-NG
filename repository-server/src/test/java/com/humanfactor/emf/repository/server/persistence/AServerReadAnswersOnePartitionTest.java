package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.partition.PartitionReads;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Step 2 of {@code docs/design/partition-scoped-reads.md}: a server read that answers one partition.</b>
 *
 * <h2>What has to be true for this to be the feature rather than a convenience</h2>
 *
 * A method that returned one partition's members by resolving the project and filtering it would satisfy every
 * assertion about <em>content</em> and none of the point. So the content assertions are the easy half here, and
 * the half that matters is the <b>scope</b>: that the read decodes the partition and not the project.
 *
 * <p>That is measured two ways, neither of them a timing:
 *
 * <ul>
 *   <li>{@link PartitionRead#snapshotElementCount()} against {@link PartitionRead#size()} — the read reports
 *       what it did not read, so a caller and a test can both see the ratio;</li>
 *   <li>and the blob-backed base's {@code residentElements()}, which must be <b>0</b> after the read. This is
 *       the one that would catch a filtering implementation: materialising the project to filter it leaves every
 *       element resident, and no assertion about the returned members would notice.</li>
 * </ul>
 *
 * <p>Timings are deliberately absent. This container's measured noise floor is about 7% and monotone, which is
 * larger than any saving a fixture of this size could show; the element counts are exact and the wall clock here
 * would only invite the reading the ledger has twice had to withdraw.
 */
class AServerReadAnswersOnePartitionTest {

    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "a commit");
    private static final String P = "lib";

    /** 1 catalogue + 40 releases × 25 tracks = 1,041 elements in 41 partitions. */
    private static final int RELEASES = 40;
    private static final int PER_RELEASE = 25;

    @Test
    void the_read_answers_one_partitions_members_and_reports_what_it_skipped() {
        Fixture f = declared();

        PartitionRead read = f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).orElseThrow(
                () -> new AssertionError("a declared project with a FORMAT_5 snapshot must serve a scoped read"));

        assertEquals(id("release-7"), read.root());
        assertEquals(PER_RELEASE + 1, read.size(), "the release and its tracks, and nothing else");
        assertEquals(1 + RELEASES * (PER_RELEASE + 1), read.snapshotElementCount(),
                "and it reports the whole snapshot's size, which is what makes the saving visible");

        // Exactly the right members, by id -- not merely the right number of them.
        Set<ModelElementId> expected = new HashSet<>();
        expected.add(id("release-7"));
        for (int t = 0; t < PER_RELEASE; t++) {
            expected.add(id("r7-t" + t));
        }
        assertEquals(expected, idsOf(read.members()));

        // And the elements came through whole, not as husks: an attribute set at commit time is still there.
        assertEquals("track 3 of release 7",
                read.members().elementForReading(id("r7-t3")).getAttribute("title"));

        assertTrue(read.fractionNotRead() > 0.97,
                "a 26-element read of a 1,041-element snapshot; " + read.fractionNotRead() + " is what the "
                        + "feature is for and the number a consumer would quote");
    }

    /**
     * <b>The assertion that separates this from a filter</b> — and a lesson about where it has to be made.
     *
     * <p>The first version of this test took its own {@code lazySnapshotAt} and inspected <em>that</em>
     * project's residency after calling the read through the engine. It passed. It also passed when
     * {@code elementForReading} was deliberately swapped for {@code element}, which promotes every member into
     * the overlay — the exact mistake the assertion exists to catch. The read builds its own lazy project
     * internally, so the instance the test was watching was never the instance the read touched: a vacuous
     * assertion that looked like the strongest one here.
     *
     * <p>So it is made at the seam instead. {@link PartitionReads#of} takes the snapshot, so handing it one the
     * test holds makes the project under observation the project the read uses. Verified by the same injection,
     * which now fails.
     */
    @Test
    void the_read_leaves_the_rest_of_the_snapshot_undecoded() {
        Fixture f = declared();

        Snapshot snapshot = f.provider.lazySnapshotAt(P, VersionId.of("v1")).orElseThrow();
        BlobBackedProject lazy = (BlobBackedProject) snapshot.stateOwned();
        assertEquals(0, lazy.residentElements(), "a freshly indexed blob holds nothing yet");

        PartitionRead read = PartitionReads
                .of(snapshot, f.provider.declarationFingerprint(P).orElseThrow(), id("release-7"))
                .orElseThrow();
        assertEquals(PER_RELEASE + 1, read.size());

        assertEquals(0, lazy.residentElements(),
                "the scoped read promoted elements into the overlay, which means it went through element() "
                        + "rather than elementForReading() -- or materialised the project to filter it. Either "
                        + "way the saving is gone and no assertion about the returned members would show it");
    }

    // ---- the five ways it declines, which are one answer -----------------------------------------------------

    @Test
    void a_project_that_declared_no_cut_is_declined_rather_than_walked() {
        Fixture f = undeclared();
        assertTrue(f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).isEmpty(),
                "without a declaration there is no partitioning to read, and answering by walking the project "
                        + "would make the feature unobservable -- every call would succeed and none would say "
                        + "whether it had been scoped");
    }

    @Test
    void a_declaration_that_has_moved_since_the_snapshot_is_declined() {
        Fixture f = declared();
        // The metamodel evolves: `contains` starts to cut as well. v1's partitions are now the wrong shape.
        f.provider.setFragmenting(P, "releases,contains");

        assertTrue(f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).isEmpty(),
                "the stored partitioning was computed under the old cut, so serving it would hand back a "
                        + "subset that looks exactly like a correct one");
    }

    @Test
    void an_element_the_snapshot_does_not_hold_is_declined() {
        Fixture f = declared();
        assertTrue(f.engine.readPartition(P, VersionId.of("v1"), id("release-999")).isEmpty());
    }

    /**
     * <b>Any member addresses the partition, and the read reports the real root.</b> Found by this test failing
     * against a first implementation that echoed the caller's id into {@link PartitionRead#root()}: asking for a
     * track returned release-7's members under a {@code root()} of {@code r7-t3}, a result that misdescribed
     * itself. Widening rather than refusing is what step 4 needs — a proxy holds a target id and does not know
     * whether it is a root.
     */
    @Test
    void any_member_addresses_its_partition_and_the_read_names_the_true_root() {
        Fixture f = declared();

        PartitionRead viaTrack = f.engine.readPartition(P, VersionId.of("v1"), id("r7-t3")).orElseThrow();
        PartitionRead viaRoot = f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).orElseThrow();

        assertEquals(id("release-7"), viaTrack.root(),
                "asked by a member, it must name the partition's root and not echo back what it was given");
        assertEquals(idsOf(viaRoot.members()), idsOf(viaTrack.members()), "the same partition either way");
    }

    @Test
    void a_version_with_no_snapshot_is_declined() {
        // Its own fixture at an interval of 5: the shared one snapshots every version, so under it this case
        // does not exist. The first draft asserted it there and failed -- correctly, against a v2 that did
        // carry a snapshot.
        Fixture f = fixture(5);
        f.provider.setContainment(P, "releases,contains");
        f.provider.setFragmenting(P, "releases");
        f.engine.commit(P, new ChangePackage(List.of(
                new AttributeOperation(id("r7-t3"), "title", null, "edited")), LOG), LOG);

        assertTrue(f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).isEmpty(),
                "v1 is a delta under an interval of 5, so it carries no snapshot -- and an index is the only "
                        + "thing this read is built on");
    }

    /**
     * <b>At the default snapshot interval the head is usually a delta, and so usually cannot be scoped.</b>
     *
     * <p>Found by step 3's HTTP test failing: it committed once against a service built the ordinary way, and
     * the scoped call answered the negative. `VersioningEngine`'s default interval is 5, so v0 carries a
     * snapshot and v1–v4 do not — and a partition-scoped read is index-based, with only snapshots having an
     * index. **Four branch heads in five cannot serve one.**
     *
     * <p>That is a property of the feature as built, not of the fixture, and it is pinned here so it cannot be
     * mistaken for a bug later or quietly forgotten. The caller's fallback is correct in those cases and the
     * client counts them, which is exactly why step 2 refused to fall back silently: a deployment at interval 5
     * would otherwise look identical to one where partitioning works.
     */
    @Test
    void at_the_default_interval_most_heads_are_deltas_and_cannot_be_scoped() {
        Fixture f = fixture(5);
        f.provider.setContainment(P, "releases,contains");
        f.provider.setFragmenting(P, "releases");

        // v1..v4 are deltas under an interval of 5; none of them can be scoped.
        for (int i = 1; i <= 4; i++) {
            f.engine.commit(P, new ChangePackage(List.of(
                    new AttributeOperation(id("r0-t0"), "title", null, "edit " + i)), LOG), LOG);
            assertTrue(f.engine.readPartition(P, VersionId.of("v" + i), id("release-7")).isEmpty(),
                    "v" + i + " is a delta and carries no index to read a partition out of");
        }

        // v5 snapshots, and the same question is answerable there.
        f.engine.commit(P, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "edit 5")), LOG), LOG);
        assertTrue(f.engine.readPartition(P, VersionId.of("v5"), id("release-7")).isPresent(),
                "the fifth commit snapshots, so the scoped read works there -- one head in five");
    }

    /** A provider without the capability answers empty rather than throwing, so the engine stays usable. */
    @Test
    void a_provider_that_cannot_serve_scoped_reads_answers_empty() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 5);
        engine.share(P, catalogue(), LOG);
        assertTrue(engine.readPartition(P, VersionId.of("v0"), id("release-7")).isEmpty(),
                "the in-memory provider holds decoded versions and has no index to read a partition out of");
    }

    /** A fragment is not a project, and the type says so — pinned against a future convenience. */
    @Test
    void a_partition_read_is_not_a_project() {
        assertFalse(Project.class.isAssignableFrom(PartitionRead.class),
                "PartitionRead must never become a Project. A fragment used as a commit base states that every "
                        + "element outside the partition was deleted -- a clean commit, a valid blob, and a "
                        + "destroyed project. Reaching through members() is the point, not an inconvenience");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /**
     * <b>Encryption at rest is no longer a reason a scoped read declines — and this test is the record of the
     * claim it replaces.</b>
     *
     * <h2>What it used to assert, and why that was right at the time</h2>
     *
     * One commit ago this method asserted the opposite: that a node with {@code vellum.encryption-at-rest}
     * could not serve a scoped read at all, for any project at any snapshot interval. That was true.
     * {@code lazySnapshotAt} opened with {@code !(codec instanceof BinaryVersionCodec) -> empty}, and
     * {@code EncryptingVersionCodec} implements the interface rather than extending that class. It was pinned
     * rather than fixed because making it work means indexing decrypted bytes, which is a decision about where
     * plaintext lives.
     *
     * <p><b>That decision was taken: encryption at rest is a real deployment posture here</b>, so the
     * capability moved onto {@code VersionCodec.lazySnapshot} and the encrypting codec answers it by decrypting
     * and delegating. The exposure argument is that there is no new exposure — {@code decode} on that codec
     * <em>is</em> the lazy read, so an ordinary resolve has always decrypted into the same heap and retained
     * more of it.
     *
     * <h2>Why the method stays instead of being deleted</h2>
     *
     * A claim a fix has retired is kept with its explanation rather than removed, which is this repository's
     * rule for the falsification manifest and is the same question here: a reader who finds the old assertion
     * in history needs to know it was correct and was superseded, not wonder whether it was wrong. Deleting it
     * would also leave this class — whose job is <em>the reasons a scoped read declines</em> — silently no
     * longer covering a reason it used to list.
     *
     * <p>The old version is also a small lesson in fixture economy worth keeping: it passed a {@code null}
     * keyring, on the stated ground that the gate refused before anything was decrypted, so reaching the
     * keyring at all would have been the bug. After the fix it reached it and threw {@code NullPointerException}
     * — <b>the failure was itself the evidence the codec is now being asked.</b>
     *
     * @see com.humanfactor.emf.repository.server.persistence.AnEncryptedNodeServesScopedReadsTest the coverage
     *      that now carries this, through a real cipher and with the stored bytes checked to still be sealed
     */
    @Test
    void a_node_encrypting_at_rest_now_serves_a_scoped_read() {
        Fixture f = declared();
        assertTrue(f.engine.readPartition(P, VersionId.of("v1"), id("release-7")).isPresent(),
                "the control: this fixture scopes before the codec is swapped");

        f.provider.withCodec(new EncryptingVersionCodec(
                new com.humanfactor.emf.repository.server.codec.BinaryVersionCodec(),
                new com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring().withTenant("acme"),
                projectId -> "acme"));

        // The already-stored blobs are plaintext, so this provider now opens a cipher over them and the codec
        // declines rather than guessing -- which is the honest answer and not the subject of this test. What is
        // asserted is the thing that changed: lazySnapshotAt no longer refuses on the codec's CLASS. A blob
        // this codec sealed itself is read back scoped in AnEncryptedNodeServesScopedReadsTest, where the
        // fixture seals from the first write.
        // The cipher is REACHED, and that is the whole assertion. These blobs were written in plaintext, so an
        // encrypting codec opening them finds no key generation and throws -- which is what the ordinary read
        // does on the same node for the same reason, and is pre-existing: turning the flag on over an existing
        // plaintext store is not a migration path, on either path.
        //
        // The throw is therefore the evidence, and it is the exact inverse of what this method used to say. The
        // old version passed a `null` keyring on the ground that "reaching the keyring at all would be the
        // bug"; now reaching it is the fix, and the first run after the change proved it by NPEing on that null.
        com.humanfactor.emf.repository.crypto.CipherException reached =
                assertThrows(com.humanfactor.emf.repository.crypto.CipherException.class,
                        () -> f.provider.lazySnapshotAt(P, VersionId.of("v1")),
                        "the store must ASK the codec rather than refusing on `instanceof BinaryVersionCodec`. "
                                + "An empty Optional here would mean the class check is back and the capability "
                                + "is off on every encrypted node again");
        assertTrue(reached.getMessage().contains("no key"),
                "and it failed inside the cipher over foreign bytes, not somewhere incidental: " + reached);

        // The ordinary read fails the same way on the same node, which is what makes the line above a statement
        // about the codec meeting plaintext rather than about scoped reads being special.
        assertThrows(com.humanfactor.emf.repository.crypto.CipherException.class,
                () -> f.provider.version(P, VersionId.of("v1")),
                "a whole-project read of a plaintext blob through an encrypting codec throws too -- so the "
                        + "scoped path is not being held to a different standard here");
    }

    private record Fixture(JdbcPersistenceProvider provider, VersioningEngine engine) {
    }

    private static Fixture declared() {
        Fixture f = undeclared();
        f.provider.setContainment(P, "releases,contains");
        f.provider.setFragmenting(P, "releases");
        // v1 carries the first snapshot written under the declaration -- v0 predates it, by the share flow's
        // shape, which PartitionsAreAssignedAtCommitTest pins separately.
        f.engine.commit(P, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "touched")), LOG), LOG);
        return f;
    }

    private static Fixture undeclared() {
        return fixture(1); // snapshot every version, so v1 carries one
    }

    private static Fixture fixture(int snapshotInterval) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:scoped-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1");
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        VersioningEngine engine = new VersioningEngine(provider, snapshotInterval);
        engine.share(P, catalogue(), LOG);
        return new Fixture(provider, engine);
    }

    private static Project catalogue() {
        InMemoryProject project = new InMemoryProject();
        ModelElement catalogue = ModelElement.create(id("catalogue"), "Catalogue");
        project.addElement(catalogue);
        for (int r = 0; r < RELEASES; r++) {
            ModelElementId releaseId = id("release-" + r);
            ModelElement release = ModelElement.create(releaseId, "Release");
            project.addElement(release);
            catalogue.references("releases").add(releaseId);
            for (int t = 0; t < PER_RELEASE; t++) {
                ModelElementId trackId = id("r" + r + "-t" + t);
                ModelElement track = ModelElement.create(trackId, "Track");
                track.setAttribute("title", "track " + t + " of release " + r);
                project.addElement(track);
                release.references("contains").add(trackId);
            }
        }
        return project;
    }

    private static Set<ModelElementId> idsOf(Project project) {
        Set<ModelElementId> ids = new HashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ids.add(id);
        }
        return ids;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }
}
