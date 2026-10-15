package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What a decoded version holds</b> — ADR 0017 §5.2's other half, which that record carried as owed through
 * three addenda.
 *
 * <h2>The sentence this is</h2>
 *
 * <p>§5.2: "{@code VersionCodec.decode(byte[])} today hands back a graph and lets the caller drop the array;
 * afterwards, the array (or a handle to the stored blob) is what the snapshot <em>is</em>.
 * {@code CachingPersistenceProvider} is exactly such a caller — and for it this is an improvement rather than a
 * cost, since it already prices cached versions with {@code sizeOf} and today retains the materialised graph."
 * The cache's weight for a decoded entry is the blob's length to the byte, and the measurement put what it
 * retained at <b>7.9 to 10.7 times</b> that ({@code HowMuchBiggerAGraphIsThanItsBlobTest}). So this is not a
 * tidy-up: it is the difference between a byte budget that means something and one that is out by an order of
 * magnitude.
 *
 * <h2>What must stay true, which is the whole risk</h2>
 *
 * <p>A {@code Project} read through bytes has to be indistinguishable from one built in heap — the claim
 * {@code ProjectContract} and {@code BlobBackedProjectContractTest} hold for the resolve path, now extended to
 * every caller of {@code version()}. The three things a decode could plausibly get wrong, each asserted below:
 * the elements and their attributes must be identical to the materialised read's, the stored digest must be
 * carried rather than recomputed, and the <em>change package</em> must still be built — a version's operations
 * are what a history read and a replay are made of, and nothing is saved by deferring them.
 *
 * <h2>And what deliberately still materialises</h2>
 *
 * <p>Two cases, both of which the store decides and neither of which is a preference:
 *
 * <ul>
 *   <li><b>A pending format migration.</b> {@code reencodeOnRead} rewrites the row from the version just read,
 *       and the copy-forward encode writes unchanged elements out of the base blob verbatim — so a lazy read
 *       would carry the superseded framing into the new blob. This is the same rule {@code lazySnapshotAt}
 *       already states, and the regression that taught it is the one {@code TunableSettingsWiringTest} caught
 *       when the cache first began serving resolves lazily.</li>
 *   <li><b>The eager opt-out.</b> {@code withEagerSnapshotReads()} is documented as the way back if something
 *       downstream turns out to depend on the materialised implementation. A switch that reached one of the two
 *       read paths would not be that.</li>
 * </ul>
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class WhatADecodedVersionHoldsTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "decode");
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId CHAPTER = ModelElementId.fromString("chapter");
    private static int dbSeq;

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Nested
    class The_snapshot_a_decode_hands_back {

        @Test
        void reads_through_the_blob_where_the_materialising_decode_builds_a_graph() {
            byte[] blob = encodedHead();

            Version lazily = codec.decode("p", blob);
            Version eagerly = codec.decodeMaterialised("p", blob);

            assertInstanceOf(BlobBackedProject.class, lazily.snapshot().stateOwned(),
                    "a decoded snapshot must be read through the stored bytes (ADR 0017 §5.2)");
            assertInstanceOf(InMemoryProject.class, eagerly.snapshot().stateOwned(),
                    "and the materialising decode must still build one, or the opt-out it exists for is gone");
        }

        @Test
        void and_the_two_read_the_same_project() {
            byte[] blob = encodedHead();

            assertSameProject(codec.decodeMaterialised("p", blob).snapshot().stateOwned(),
                    codec.decode("p", blob).snapshot().stateOwned());
        }

        @Test
        void carries_the_stored_digest_rather_than_recomputing_one() {
            byte[] blob = encodedHead();

            assertEquals(codec.decodeMaterialised("p", blob).snapshot().stateDigest(),
                    codec.decode("p", blob).snapshot().stateDigest(),
                    "the digest beside a snapshot is what was certified at commit; a lazy read must carry it");
        }

        /**
         * The half that must <b>not</b> become lazy. A version's operations are what a history read and a
         * replay are made of, and deferring them would save nothing — {@code lazySnapshot} already returns a
         * snapshot alone for the caller that wants neither (phase 9).
         */
        @Test
        void still_builds_the_change_package() {
            // A version carrying BOTH a snapshot and operations, which the root does not: `share` creates a
            // project rather than operating on one, so a root's package is empty and this test would have
            // asserted nothing. At interval 1 every commit snapshots, so the first one carries both.
            byte[] blob = encodedSnapshotWithOperations();

            ChangePackage cp = codec.decode("p", blob).changePackage();

            assertTrue(codec.decode("p", blob).hasSnapshot(), "the fixture must carry a snapshot to defer");
            assertEquals(1, cp.operations().size(), "the operations must survive the lazy snapshot read");
            assertEquals(codec.decodeMaterialised("p", blob).changePackage().operations().size(),
                    cp.operations().size());
            assertEquals("tester", cp.logMessage().author());
            assertEquals("Red", codec.decode("p", blob).snapshot().stateOwned()
                    .elementForReading(BOOK).getAttribute("title"),
                    "and the snapshot beside them is the post-commit state");
        }

        @Test
        void gives_each_caller_its_own_project_over_the_same_bytes() {
            byte[] blob = encodedHead();

            Project first = codec.decode("p", blob).snapshot().state();
            Project second = codec.decode("p", blob).snapshot().state();
            first.element(BOOK).setAttribute("title", "edited by the first");

            assertNotSame(first, second);
            assertEquals("Blue", second.elementForReading(BOOK).getAttribute("title"),
                    "one reader's edit reached another's project");
            assertEquals("Blue", new String(readTitleFromBlob(blob)),
                    "and the bytes under them were edited, which a stored blob must never be");
        }

        /** A version with no snapshot has nothing to defer, so both decodes are the same read. */
        @Test
        void is_absent_for_a_version_that_carries_none() {
            byte[] blob = encodedCommit();

            assertFalse(codec.decode("p", blob).hasSnapshot());
            assertFalse(codec.decodeMaterialised("p", blob).hasSnapshot());
            assertEquals(1, codec.decode("p", blob).changePackage().operations().size());
        }
    }

    @Nested
    class What_the_store_hands_back {

        @Test
        void is_read_through_the_blob_by_default() {
            JdbcPersistenceProvider store = new JdbcPersistenceProvider(freshDatabase());
            VersionId head = new VersioningEngine(store, 25).share("p", bookProject(), LOG).id();

            assertInstanceOf(BlobBackedProject.class, store.version("p", head).snapshot().stateOwned(),
                    "a version read from the store must hold its blob, which is what the snapshot cache then "
                            + "retains for the weight it already recorded");
        }

        @Test
        void materialises_under_the_eager_opt_out() {
            DataSource ds = freshDatabase();
            JdbcPersistenceProvider store = new JdbcPersistenceProvider(ds);
            VersionId head = new VersioningEngine(store, 25).share("p", bookProject(), LOG).id();

            JdbcPersistenceProvider eager = new JdbcPersistenceProvider(ds).withEagerSnapshotReads();

            assertInstanceOf(InMemoryProject.class, eager.version("p", head).snapshot().stateOwned(),
                    "withEagerSnapshotReads is documented as the way back to the materialised implementation; "
                            + "a switch that reaches only the resolve's lazy read is not that");
        }

        /**
         * <b>Laziness yields to a pending migration</b>, in the store's own words for the lazy snapshot read.
         *
         * <p>The hazard is specific: a blob-backed project's unchanged elements are copied forward out of the
         * base blob verbatim by {@code writeProject}, so re-encoding one to upgrade its row would write the
         * <em>old</em> framing into the new blob. The codec here reports every blob as superseded and records
         * which decode the store asked for, which is the rule stated as a fact about one call rather than
         * inferred from a format rollout.
         */
        @Test
        void materialises_when_the_row_is_about_to_be_rewritten() {
            RecordingCodec recording = new RecordingCodec(new BinaryVersionCodec());
            DataSource ds = freshDatabase();
            VersionId head = new VersioningEngine(new JdbcPersistenceProvider(ds), 25)
                    .share("p", bookProject(), LOG).id();
            JdbcPersistenceProvider migrating = new JdbcPersistenceProvider(ds)
                    .withCodec(recording)
                    .withReencodeOnRead();

            Version read = migrating.version("p", head);

            assertInstanceOf(InMemoryProject.class, read.snapshot().stateOwned(),
                    "the read that feeds a rewrite must materialise, or the copy-forward encode carries the "
                            + "superseded element framing into the upgraded blob");
            assertEquals(List.of("decodeMaterialised"), recording.calls,
                    "and it must ask for that explicitly rather than hope: " + recording.calls);
        }
    }

    /** Reports every blob as superseded and remembers which decode it was asked for. */
    private static final class RecordingCodec implements VersionCodec {

        private final VersionCodec base;
        private final List<String> calls = new ArrayList<>();

        RecordingCodec(VersionCodec base) {
            this.base = base;
        }

        @Override
        public byte[] encode(String projectId, Version version) {
            return base.encode(projectId, version);
        }

        @Override
        public void encodeTo(OutputStream out, String projectId, Version version) throws IOException {
            base.encodeTo(out, projectId, version);
        }

        @Override
        public Version decode(String projectId, byte[] data) {
            calls.add("decode");
            return base.decode(projectId, data);
        }

        @Override
        public Version decodeMaterialised(String projectId, byte[] data) {
            calls.add("decodeMaterialised");
            return base.decodeMaterialised(projectId, data);
        }

        @Override
        public boolean shouldReencode(String projectId, byte[] data) {
            return true; // every blob is superseded, so the rewrite path is always the one under test
        }
    }

    // ---- fixture -------------------------------------------------------------------------------------------

    /** The root version of a shared project: the one version certain to carry a snapshot. */
    private byte[] encodedHead() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        Version shared = new VersioningEngine(store, 25).share("p", bookProject(), LOG);
        return codec.encode("p", shared);
    }

    /** A commit at snapshot interval 1: it carries a change package <b>and</b> a snapshot. */
    private byte[] encodedSnapshotWithOperations() {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 1);
        engine.share("p", bookProject(), LOG);
        Version committed = engine.commit("p", com.humanfactor.emf.repository.version.Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", "Blue", "Red")), LOG), LOG);
        assertTrue(committed.hasSnapshot(), "at interval 1 every commit snapshots");
        return codec.encode("p", committed);
    }

    /** A commit mid-interval, which carries operations and no snapshot. */
    private byte[] encodedCommit() {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, 25);
        engine.share("p", bookProject(), LOG);
        Version committed = engine.commit("p", com.humanfactor.emf.repository.version.Branch.DEFAULT,
                new ChangePackage(List.of(new AttributeOperation(BOOK, "title", "Blue", "Red")), LOG), LOG);
        assertFalse(committed.hasSnapshot(), "the fixture's commit must be mid-interval to carry no snapshot");
        return codec.encode("p", committed);
    }

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Blue");
        p.addElement(book);
        p.addElement(ModelElement.create(CHAPTER, "Chapter"));
        return p;
    }

    /** The title as the blob spells it, so "the bytes were not edited" is read rather than assumed. */
    private byte[] readTitleFromBlob(byte[] blob) {
        Project fromBytes = new BinaryVersionCodec().decode("p", blob).snapshot().stateOwned();
        return String.valueOf(fromBytes.elementForReading(BOOK).getAttribute("title")).getBytes();
    }

    private static void assertSameProject(Project expected, Project actual) {
        List<ModelElementId> expectedIds = new ArrayList<>();
        expected.elementIds().forEach(expectedIds::add);
        List<ModelElementId> actualIds = new ArrayList<>();
        actual.elementIds().forEach(actualIds::add);
        assertEquals(expectedIds, actualIds, "the two reads disagree on which elements the snapshot has");
        for (ModelElementId id : expectedIds) {
            ModelElement a = expected.elementForReading(id);
            ModelElement b = actual.elementForReading(id);
            assertEquals(a.type(), b.type(), id + ": type");
            assertEquals(a.attributes(), b.attributes(), id + ": attributes");
            assertEquals(a.allReferences(), b.allReferences(), id + ": references");
        }
        assertTrue(actual.contains(BOOK));
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:decoded-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }
}
