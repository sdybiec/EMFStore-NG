package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.partition.PartitionReads;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Partition-scoped reads against a real PostgreSQL.</b>
 *
 * <h2>Why this is its own class and why it was missing</h2>
 *
 * Every test of partitioning runs on H2, and the ledger recorded this as the feature's oldest unexamined
 * corner: the Postgres tier's five tests cover the fleet-shared stores and not one of them touches a
 * declaration or a scoped read. The gap mattered because **this feature's saving lives in the one column whose
 * storage class differs by dialect.**
 *
 * <p>`VellumSchema` says it outright: `versions.data` is "the ONE column whose storage class has to differ by
 * dialect" — `BYTEA` on PostgreSQL, which TOASTs a large value out of line, against `BLOB` on H2, chosen
 * because H2's `BYTEA` is held inline and retained 8–9× per row. A partition-scoped read is built entirely on
 * reading that column *lazily*: `PartitionReads.of` requires the snapshot's state to be a
 * {@link BlobBackedProject}, and `JdbcPersistenceProvider.lazySnapshotAt` carries comments about
 * `rs.getBytes` materialising the whole BYTEA where `getBinaryStream` does not. So "does the scoped read still
 * avoid decoding the snapshot on Postgres" is a real question with a dialect-specific answer, and it had never
 * been asked.
 *
 * <p>Gated on `POSTGRES_URL` like its sibling — **not** on `vellum.torture`, so the 18 gated methods the
 * torture invariant counts are untouched by this file.
 *
 * <p>Keyed by a unique per-run project id, per the sibling's convention, so reruns against the same database
 * neither collide nor interfere.
 */
@EnabledIfEnvironmentVariable(named = "POSTGRES_URL", matches = ".+")
class PostgresPartitionedReadIntegrationTest {

    private static final String CONTAINMENT = "releases,contains";
    private static final String FRAGMENTING = "releases";
    private static final LogMessage LOG = new LogMessage("pg-it", Instant.ofEpochSecond(1), "partitioned");
    private static final int RELEASES = 8;
    private static final int PER_RELEASE = 6;
    /** The catalogue root plus every release and track. */
    private static final int SNAPSHOT_ELEMENTS = 1 + RELEASES * (1 + PER_RELEASE);

    private static PooledDataSource pool;

    @BeforeAll
    static void connect() {
        DriverManagerDataSource physical = new DriverManagerDataSource(
                System.getenv("POSTGRES_URL"), System.getenv("POSTGRES_USER"), System.getenv("POSTGRES_PASSWORD"));
        pool = new PooledDataSource(physical, 4, 5_000);
    }

    @AfterAll
    static void disconnect() {
        if (pool != null) {
            pool.close();
        }
    }

    /** The declaration's two columns, written and read as one, on the dialect that actually stores them. */
    @Test
    void a_declaration_is_published_and_read_back_whole() {
        Fixture f = undeclared();

        assertTrue(f.provider.declaration(f.projectId).isEmpty(), "nothing published yet");

        f.provider.setDeclaration(f.projectId, CONTAINMENT, FRAGMENTING);

        assertEquals(new PersistenceProvider.Declaration(CONTAINMENT, FRAGMENTING),
                f.provider.declaration(f.projectId).orElseThrow(),
                "one UPDATE of two VARCHAR columns and one SELECT of them, against real Postgres");
        assertTrue(f.provider.declarationFingerprint(f.projectId).isPresent());

        f.provider.setDeclaration(f.projectId, CONTAINMENT, null);
        assertTrue(f.provider.declaration(f.projectId).isEmpty(), "and a retraction clears it");
    }

    /** A commit under a declaration stamps a partitioning into a BYTEA blob, and the read finds it. */
    @Test
    void a_partition_is_stamped_at_commit_and_read_back_from_bytea() {
        Fixture f = declared();

        PartitionRead read = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("Postgres served no partition. The blob is stamped at commit by "
                        + "assignmentFor and read back through lazySnapshotAt; on this dialect `data` is BYTEA "
                        + "rather than BLOB, which is the one storage difference the schema declares"));

        assertEquals(id("release-3"), read.root(), "asked by a track, answered with its release");
        assertEquals(PER_RELEASE + 1, read.size(), "the release and its six tracks");
        assertEquals(SNAPSHOT_ELEMENTS, read.snapshotElementCount(),
                "and the whole snapshot's size, so the saving is reported rather than assumed");
    }

    /**
     * <b>The dialect-sensitive claim, and the reason this class exists.</b>
     *
     * The feature's whole point is not reading the rest of the snapshot. That is a property of
     * `lazySnapshotAt`, which on this dialect streams a BYTEA through `getBinaryStream` — where the same
     * method's own comments record that `rs.getBytes` would materialise the column instead. A Postgres driver
     * or pool that buffered the stream would leave every assertion above passing while the saving was gone.
     *
     * <p>Asserted at the seam, for the reason the H2 test records: an earlier version of that assertion
     * inspected its own fixture's project while the read built another, and passed with `elementForReading`
     * swapped for `element`. Handing {@link PartitionReads#of} a snapshot the test holds makes the project
     * under observation the project the read uses.
     */
    @Test
    void the_read_leaves_the_rest_of_the_bytea_snapshot_undecoded() {
        Fixture f = declared();

        Snapshot snapshot = f.provider.lazySnapshotAt(f.projectId, f.head).orElseThrow(
                () -> new AssertionError("no lazy snapshot on Postgres, so the scoped read cannot be scoped: "
                        + "PartitionReads.of requires a BlobBackedProject"));
        BlobBackedProject lazy = (BlobBackedProject) snapshot.stateOwned();
        assertEquals(0, lazy.residentElements(), "a freshly indexed BYTEA blob holds nothing yet");

        PartitionRead read = PartitionReads
                .of(snapshot, f.provider.declarationFingerprint(f.projectId).orElseThrow(), id("r3-t2"))
                .orElseThrow();
        assertEquals(PER_RELEASE + 1, read.size());

        assertEquals(0, lazy.residentElements(),
                "the scoped read decoded elements into the overlay on Postgres. Every assertion about the "
                        + "returned members would still pass, and the saving this feature exists for would be "
                        + "gone -- which is exactly what a dialect difference in blob streaming would look like");
    }

    /** The fingerprint gate works on stored bytes written by this dialect, not only on H2's. */
    @Test
    void a_declaration_that_moved_is_refused_on_postgres_too() {
        Fixture f = declared();
        assertTrue(f.engine.readPartition(f.projectId, f.head, id("r3-t2")).isPresent(), "scoped before the move");

        f.provider.setDeclaration(f.projectId, CONTAINMENT, "releases,contains");

        assertTrue(f.engine.readPartition(f.projectId, f.head, id("r3-t2")).isEmpty(),
                "the stored partitioning was computed under the old cut, and serving it would hand back a "
                        + "subset that looks exactly like a correct one");
    }

    /**
     * <b>The snapshot-interval interaction, on the dialect that stores the blobs.</b> The H2 suite pins this as
     * a property of the feature as built — a scoped read is index-based, only snapshots carry an index, so at
     * the default interval of 5 four branch heads in five cannot be scoped. The ledger listed it as one of
     * three H2-only paths, and it is dialect-sensitive in the direction that matters: a delta's {@code data} is
     * BYTEA here too, and the failure to rule out is not a decline but a delta blob mistaken for an indexed
     * one, which would hand back a subset that looks exactly like a correct partition.
     */
    @Test
    void at_the_default_interval_a_delta_head_cannot_be_scoped_on_postgres() {
        Fixture f = undeclared(5);
        f.provider.setDeclaration(f.projectId, CONTAINMENT, FRAGMENTING);

        for (int i = 1; i <= 4; i++) {
            VersionId delta = f.engine.commit(f.projectId, new ChangePackage(List.of(
                    new AttributeOperation(id("r0-t0"), "title", null, "edit " + i)), LOG), LOG).id();
            assertTrue(f.engine.readPartition(f.projectId, delta, id("r3-t2")).isEmpty(),
                    "commit " + i + " of 5 is a delta and carries no index; declining is the only correct "
                            + "answer, and returning members here would be a wrong subset rather than an error");
        }

        VersionId snapshotted = f.engine.commit(f.projectId, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "edit 5")), LOG), LOG).id();

        assertTrue(f.engine.readPartition(f.projectId, snapshotted, id("r3-t2")).isPresent(),
                "the fifth commit snapshots, so the same question is answerable there -- one head in five, on "
                        + "Postgres as on H2");
    }

    /**
     * <b>The commit-path assignment walk, read back from BYTEA: any member addresses its partition and the read
     * names the true root.</b> The other H2-only path the ledger named. The sibling test asks by one track; this
     * asks by several members at different depths and by the root itself, and requires the same answer — which
     * is what makes the stamped assignment a partition rather than a lookup that happens to work for one id.
     */
    @Test
    void any_member_addresses_its_partition_and_the_read_names_the_true_root_on_bytea() {
        Fixture f = declared();

        PartitionRead viaRoot = f.engine.readPartition(f.projectId, f.head, id("release-3")).orElseThrow();
        PartitionRead viaFirst = f.engine.readPartition(f.projectId, f.head, id("r3-t0")).orElseThrow();
        PartitionRead viaLast = f.engine.readPartition(f.projectId, f.head, id("r3-t" + (PER_RELEASE - 1)))
                .orElseThrow();

        for (PartitionRead read : List.of(viaRoot, viaFirst, viaLast)) {
            assertEquals(id("release-3"), read.root(),
                    "every member of a partition must name the partition's root, not echo back what it was "
                            + "given");
            assertEquals(PER_RELEASE + 1, read.size(), "and the same partition, whichever member asked");
        }
        assertEquals(memberIds(viaRoot), memberIds(viaFirst), "identical membership, asked by root and by leaf");
        assertEquals(memberIds(viaRoot), memberIds(viaLast), "and by the last leaf");

        PartitionRead other = f.engine.readPartition(f.projectId, f.head, id("r5-t1")).orElseThrow();
        assertEquals(id("release-5"), other.root(), "a different release is a different partition");
        assertNotEquals(memberIds(viaRoot), memberIds(other),
                "which is the control: if every ask returned one set, the three assertions above would hold "
                        + "for a walk that ignored its argument entirely");
    }

    /** An id the snapshot does not hold is declined rather than guessed at, on this dialect too. */
    @Test
    void an_element_the_snapshot_does_not_hold_is_declined_on_postgres() {
        Fixture f = declared();

        assertTrue(f.engine.readPartition(f.projectId, f.head, id("no-such-element")).isEmpty(),
                "an unknown id has no partition; answering one would mean the walk invented a root");
    }

    private static java.util.Set<String> memberIds(PartitionRead read) {
        java.util.Set<String> ids = new java.util.TreeSet<>();
        for (ModelElementId memberId : read.members().elementIds()) {
            ids.add(memberId.toString());
        }
        return ids;
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private record Fixture(String projectId, JdbcPersistenceProvider provider, VersioningEngine engine,
                           VersionId head) {
    }

    /** Declared, with one commit after the declaration so the head's snapshot carries a partitioning. */
    private static Fixture declared() {
        Fixture f = undeclared();
        f.provider.setDeclaration(f.projectId, CONTAINMENT, FRAGMENTING);
        VersionId head = f.engine.commit(f.projectId, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "touched")), LOG), LOG).id();
        return new Fixture(f.projectId, f.provider, f.engine, head);
    }

    private static Fixture undeclared() {
        // Interval 1 so every version carries a snapshot: a scoped read is index-based and only a snapshot has
        // an index. The same reason the H2 fixtures give.
        return undeclared(1);
    }

    /** At an interval other than 1, so the delta heads the interval test needs actually exist. */
    private static Fixture undeclared(int snapshotInterval) {
        String projectId = "pg-partition-" + System.nanoTime();
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(pool);
        VersioningEngine engine = new VersioningEngine(provider, snapshotInterval);
        VersionId root = engine.share(projectId, catalogue(), LOG).id();
        return new Fixture(projectId, provider, engine, root);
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

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }
}
