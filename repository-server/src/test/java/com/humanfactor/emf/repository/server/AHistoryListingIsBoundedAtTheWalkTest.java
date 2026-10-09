package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.codec.JavaSerializationVersionCodec;
import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * A history listing pays for the rows it returns and nothing else (D-306).
 *
 * <h2>What D-290 left</h2>
 *
 * <p>{@code AHistoryListingCarriesNoProjectsTest} is the other half of this. It fixed what a listing
 * <b>returned</b> — every version arrived carrying the project it had stored, 1.4 GB of it on the reported
 * library — and left two costs standing, both of which the heap still pays:
 *
 * <ol>
 *   <li><b>The fetch.</b> {@code metadataOf} takes an array, so {@code rs.getBytes} had already materialised the
 *       whole column: a 285 MB blob crossed the JDBC boundary to answer a question about a log message. That is
 *       D-207's sentence, word for word, arriving by a second route three changes later.</li>
 *   <li><b>The walk.</b> The binary format writes the history chain <em>behind</em> the snapshot, so reaching
 *       the end of the blob means decoding all 855,734 of its elements and dropping them. Allocation rather than
 *       retention, which D-219 is the record of mistaking for free.</li>
 * </ol>
 *
 * <p>And underneath both: the listing's cost is the <em>chain's length</em>, however short the answer is. The
 * only caller draws a page or scopes to one entity, and neither wanted 2,663 rows.
 *
 * <h2>The three claims, and why each is tested this way</h2>
 *
 * <p><b>The prefix read stops before the snapshot</b> — asserted by counting the bytes the codec takes off the
 * stream, which is the thing itself and not a proxy for it. A reader that walked to the end would consume the
 * whole blob; this one consumes the part in front of the state.
 *
 * <p><b>A page reads a page</b> — asserted by counting the provider's reads, because "bounded at the walk" and
 * "bounded at the result" are indistinguishable in the returned list and are the entire difference being made.
 *
 * <p><b>A filter walks the whole chain</b> — asserted by planting the match at the oldest end. A filter that
 * stopped after {@code limit} rows would be fast and would report that a release edited long ago has never been
 * edited, which is worse than slow; so the bound is on matches and the walk is to the root.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class AHistoryListingIsBoundedAtTheWalkTest {

    private static final String P = "library";
    private static final LogMessage LOG =
            new LogMessage("scott", Instant.parse("2026-10-09T09:00:00Z"), "Import 8727 albums so far");

    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Nested
    class Reading_one_version_for_a_listing {

        @Test
        void stops_at_the_change_package_and_never_touches_the_snapshot() throws IOException {
            byte[] blob = codec.encode(P, withSnapshotOf(5_000));
            Counting bytes = new Counting(blob);

            Optional<ChangePackage> changes = codec.changePackageOf(P, bytes);

            assertTrue(changes.isPresent());
            assertTrue(bytes.read * 10L < blob.length,
                    "the prefix should be a small fraction of a snapshot-bearing blob, but the reader took "
                            + bytes.read + " of " + blob.length + " bytes");
        }

        @Test
        void and_still_reads_everything_a_row_is_drawn_from() throws IOException {
            // The counter-assertion. A reader that stopped one field earlier would be cheaper, would pass the
            // byte count above, and would draw a history of blank rows.
            Version stored = withSnapshotOf(500);

            ChangePackage changes = codec.changePackageOf(P, new Counting(codec.encode(P, stored))).orElseThrow();

            assertEquals("Import 8727 albums so far", changes.logMessage().message());
            assertEquals("scott", changes.logMessage().author());
            assertEquals(Instant.parse("2026-10-09T09:00:00Z"), changes.logMessage().timestamp());
            assertEquals(stored.changePackage().operations().size(), changes.operations().size());
            assertNotNull(changes.operations().get(0));
        }

        @Test
        void and_reads_a_version_that_stored_no_state_the_same_way() throws IOException {
            // The boolean this stops at is `false` here, so the reader must not depend on a snapshot block
            // being there to know where to stop.
            ChangePackage changes =
                    codec.changePackageOf(P, new Counting(codec.encode(P, withoutSnapshot()))).orElseThrow();

            assertEquals(25, changes.operations().size());
        }

        @Test
        void and_declines_bytes_it_did_not_write_rather_than_misparsing_them() throws IOException {
            // Empty is "not from these bytes", and the caller falls back to the whole-array path. A reader that
            // tried anyway would read a Java-serialization stream's class descriptor as a version id.
            byte[] legacy = new byte[] {(byte) 0xAC, (byte) 0xED, 0x00, 0x05, 0x73, 0x72};

            assertTrue(codec.changePackageOf(P, new ByteArrayInputStream(legacy)).isEmpty());
            assertTrue(codec.changePackageOf(P, new ByteArrayInputStream(new byte[0])).isEmpty());
        }

        @Test
        void and_a_codec_that_seals_its_bytes_declines_too_rather_than_handing_over_ciphertext() throws IOException {
            // EncryptingVersionCodec delegates metadataOf and deliberately refuses this: a prefix of ciphertext
            // answers nothing, and delegating would hand the inner codec noise. The refusal is unconditional,
            // which is why a codec with no keyring is enough to observe it and nothing is ever decrypted --
            // reaching the keyring at all would be the bug.
            EncryptingVersionCodec sealed = new EncryptingVersionCodec(null, project -> project);

            assertTrue(sealed.changePackageOf(P, new Counting(codec.encode(P, withoutSnapshot()))).isEmpty(),
                    "an encrypted store stays on the whole-array path, and says so here rather than by omission");
        }
    }

    @Nested
    class A_page_of_a_history {

        private CountingProvider provider;
        private VersioningEngine engine;

        @BeforeEach
        void setUp() {
            provider = new CountingProvider();
            engine = new VersioningEngine(provider, 1000); // no snapshots after the root, so the chain is long
            engine.share(P, oneElement(), LOG);
            for (int i = 0; i < 40; i++) {
                engine.commit(P, retitle("e0", "take " + i), LOG);
            }
            provider.reads = 0;
        }

        @Test
        void reads_as_many_versions_as_it_returns() {
            List<Version> page = engine.history(P, Branch.DEFAULT, 5);

            assertEquals(5, page.size());
            assertEquals(5, provider.reads,
                    "bounded at the walk, not at the result: a listing that read 41 rows to hand back 5 is "
                            + "the cost this exists to remove");
        }

        @Test
        void and_hands_them_back_oldest_first_like_the_whole_chain_does() {
            List<Version> page = engine.history(P, Branch.DEFAULT, 3);

            assertEquals(List.of("v38", "v39", "v40"),
                    page.stream().map(version -> version.id().value()).toList(),
                    "the newest three, in the order the unbounded listing uses");
        }

        @Test
        void and_a_limit_past_the_root_is_the_whole_chain_rather_than_an_error() {
            assertEquals(41, engine.history(P, Branch.DEFAULT, 10_000).size());
        }

        @Test
        void and_no_limit_reads_everything_the_way_it_always_did() {
            List<Version> whole = engine.history(P, Branch.DEFAULT);

            assertEquals(41, whole.size());
            assertEquals(41, provider.reads);
            assertEquals(ids(whole), ids(engine.history(P, Branch.DEFAULT, VersioningEngine.NO_LIMIT)),
                    "the no-argument form is the limited one with NO_LIMIT, and must stay that");
        }

        /**
         * Zero is "no limit" and not "a limit of none", which is the one way this parameter can go quietly
         * wrong: a caller computing a page size and arriving at nothing gets the old behaviour instead of a
         * history that reports itself empty.
         */
        @Test
        void and_a_limit_of_zero_is_no_limit_rather_than_an_empty_history() {
            assertEquals(41, engine.history(P, Branch.DEFAULT, 0).size());
            assertEquals(41, engine.history(P, Branch.DEFAULT, -1).size());
        }

        @Test
        void and_none_of_the_rows_carries_a_project() {
            // D-290's claim, re-asserted through the bounded path so that the new walk cannot lose it.
            assertTrue(engine.history(P, Branch.DEFAULT, 5).stream()
                    .allMatch(version -> version.snapshot() == null));
        }
    }

    @Nested
    class Every_commit_that_touched_one_element {

        private CountingProvider provider;
        private VersioningEngine engine;

        @BeforeEach
        void setUp() {
            provider = new CountingProvider();
            engine = new VersioningEngine(provider, 1000);
            engine.share(P, twoElements(), LOG);
            // The release is edited once, at the oldest end, and then forty commits touch something else.
            engine.commit(P, retitle("release-1", "Kind of Blue"), LOG);
            for (int i = 0; i < 40; i++) {
                engine.commit(P, retitle("other", "take " + i), LOG);
            }
            provider.reads = 0;
        }

        @Test
        void finds_the_one_commit_that_did_even_though_it_is_the_oldest_row() {
            List<Version> touching = engine.historyTouching(
                    P, Branch.DEFAULT, Set.of(ModelElementId.fromString("release-1")), 20);

            assertEquals(1, touching.size(), "a filter bounded at the rows read would have found nothing");
            assertEquals("v1", touching.get(0).id().value());
        }

        @Test
        void and_walks_the_chain_to_its_root_to_be_able_to_say_so() {
            engine.historyTouching(P, Branch.DEFAULT, Set.of(ModelElementId.fromString("release-1")), 20);

            assertEquals(42, provider.reads,
                    "the bound is on matches, not on rows: stopping early would report that an element edited "
                            + "long ago has never been edited");
        }

        @Test
        void and_returns_only_the_matches_however_many_rows_it_read() {
            List<Version> touching = engine.historyTouching(
                    P, Branch.DEFAULT, Set.of(ModelElementId.fromString("other")), VersioningEngine.NO_LIMIT);

            assertEquals(40, touching.size());
            assertEquals("v2", touching.get(0).id().value(), "oldest first");
            assertEquals("v41", touching.get(39).id().value());
        }

        @Test
        void and_the_limit_keeps_the_newest_matches() {
            List<Version> touching = engine.historyTouching(
                    P, Branch.DEFAULT, Set.of(ModelElementId.fromString("other")), 3);

            assertEquals(List.of("v39", "v40", "v41"),
                    touching.stream().map(version -> version.id().value()).toList());
        }

        @Test
        void and_an_element_nothing_ever_touched_gives_nothing_rather_than_everything() {
            assertTrue(engine.historyTouching(
                    P, Branch.DEFAULT, Set.of(ModelElementId.fromString("never-edited")), 20).isEmpty());
        }

        @Test
        void and_no_elements_at_all_gives_nothing_without_reading_a_row() {
            assertTrue(engine.historyTouching(P, Branch.DEFAULT, Set.of(), 20).isEmpty());
            assertEquals(0, provider.reads, "an empty question needs no history to answer it");
        }

        @Test
        void and_the_matches_carry_the_operations_the_filter_matched_on() {
            // Without this, a filter could return stripped rows and still be green above.
            Version match = engine.historyTouching(
                    P, Branch.DEFAULT, Set.of(ModelElementId.fromString("release-1")), 20).get(0);

            assertNull(match.snapshot());
            assertNotNull(match.changePackage());
            assertEquals("Import 8727 albums so far", match.changePackage().logMessage().message());
            assertFalse(match.changePackage().operations().isEmpty());
        }
    }

    /**
     * The provider's half, over a real H2 store, because the codec being able to read a prefix buys nothing if
     * the provider does not ask it to. These say <b>which path was taken</b>; the byte count above says what
     * that path costs. Either on its own is arguable.
     */
    @Nested
    class Over_a_real_store {

        private static final AtomicInteger DB = new AtomicInteger();

        private JdbcDataSource dataSource() {
            JdbcDataSource ds = new JdbcDataSource();
            ds.setURL("jdbc:h2:mem:bounded-history-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
            return ds;
        }

        @Test
        void a_listing_asks_the_codec_for_a_prefix_and_not_for_the_whole_blob() {
            WhichPath counting = new WhichPath(new BinaryVersionCodec());
            VersioningEngine engine = new VersioningEngine(
                    new JdbcPersistenceProvider(dataSource()).withCodec(counting), 1000);
            engine.share(P, oneElement(), LOG);
            for (int i = 0; i < 5; i++) {
                engine.commit(P, retitle("e0", "take " + i), LOG);
            }
            counting.reset();

            List<Version> history = engine.history(P, Branch.DEFAULT);

            assertEquals(6, history.size());
            assertEquals(6, counting.prefixReads, "one prefix read per row");
            assertEquals(0, counting.wholeBlobReads,
                    "a metadata read that fetched the whole column is D-207's cost arriving by a second route");
        }

        @Test
        void and_the_rows_say_everything_they_said_before() {
            // The counter-assertion to the path count: a provider that assembled the row from the wrong columns
            // would take the cheap path and draw a wrong history.
            VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(dataSource()), 1000);
            Version root = engine.share(P, oneElement(), LOG);
            Version edit = engine.commit(P, retitle("e0", "Kind of Blue"), LOG);

            Version listed = engine.history(P, Branch.DEFAULT).get(1);

            assertEquals(edit.id(), listed.id());
            assertEquals(edit.branch(), listed.branch());
            assertEquals(edit.sequence(), listed.sequence());
            assertEquals(root.id(), listed.previous());
            assertNull(listed.mergedFrom());
            assertEquals(edit.historyChain(), listed.historyChain(),
                    "the chain sits behind the snapshot in the blob, so this can only have come from its column");
            assertEquals("Import 8727 albums so far", listed.changePackage().logMessage().message());
            assertEquals("Kind of Blue", attributeOf(listed));
            assertNull(listed.snapshot());
        }

        @Test
        void and_a_codec_that_cannot_read_a_prefix_still_lists_a_history() {
            // The fallback arm. Java serialization has no field order to stop in, so every row here goes the old
            // way -- correctly, and only at the cost it always had.
            VersioningEngine engine = new VersioningEngine(
                    new JdbcPersistenceProvider(dataSource()).withCodec(new JavaSerializationVersionCodec()), 1000);
            engine.share(P, oneElement(), LOG);
            engine.commit(P, retitle("e0", "Kind of Blue"), LOG);

            List<Version> history = engine.history(P, Branch.DEFAULT);

            assertEquals(2, history.size());
            assertEquals("Kind of Blue", attributeOf(history.get(1)));
        }

        @Test
        void and_a_page_of_it_touches_only_the_rows_in_the_page() {
            WhichPath counting = new WhichPath(new BinaryVersionCodec());
            VersioningEngine engine = new VersioningEngine(
                    new JdbcPersistenceProvider(dataSource()).withCodec(counting), 1000);
            engine.share(P, oneElement(), LOG);
            for (int i = 0; i < 20; i++) {
                engine.commit(P, retitle("e0", "take " + i), LOG);
            }
            counting.reset();

            assertEquals(4, engine.history(P, Branch.DEFAULT, 4).size());
            assertEquals(4, counting.prefixReads);
            assertEquals(0, counting.wholeBlobReads);
        }
    }

    @Nested
    class One_version_by_id {

        @Test
        void comes_back_without_the_project_it_stored() {
            VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), 1000);
            Version root = engine.share(P, oneElement(), LOG);
            Version edit = engine.commit(P, retitle("e0", "A"), LOG);

            // An in-memory provider has no blob and takes versionMetadata's default, so this asserts the
            // engine's seam and not the codec's: a caller asking for one version is no longer asking for all
            // of them. The snapshot's absence is the byte-backed provider's job and is asserted above.
            assertEquals(edit.id(), engine.versionMetadata(P, edit.id()).id());
            assertEquals("A", attributeOf(engine.versionMetadata(P, edit.id())));
            assertEquals(root.id(), engine.versionMetadata(P, edit.id()).previous());
        }
    }

    // ---- fixtures --------------------------------------------------------------

    private static List<String> ids(List<Version> versions) {
        return versions.stream().map(version -> version.id().value()).toList();
    }

    private static Object attributeOf(Version version) {
        AbstractOperation first = version.changePackage().operations().get(0);
        return ((AttributeOperation) first).newValue();
    }

    private static Version withSnapshotOf(int elements) {
        return new Version(VersionId.of("v146"), "trunk", 146, VersionId.of("v145"), null,
                new ChangePackage(operations(), LOG), Snapshot.restored(projectOf(elements), null), "vellum-emf");
    }

    private static Version withoutSnapshot() {
        return new Version(VersionId.of("v147"), "trunk", 147, VersionId.of("v146"), null,
                new ChangePackage(operations(), LOG), null, "vellum-emf");
    }

    private static List<AbstractOperation> operations() {
        List<AbstractOperation> operations = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            operations.add(new AttributeOperation(
                    ModelElementId.fromString("e" + i), "title", null, "A track title, number " + i));
        }
        return operations;
    }

    private static InMemoryProject projectOf(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement element = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            element.setAttribute("title", "A track title of a realistic length, number " + i);
            element.setAttribute("position", i);
            project.addElement(element);
        }
        return project;
    }

    private static InMemoryProject oneElement() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("e0"), "Track"));
        return project;
    }

    private static InMemoryProject twoElements() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("release-1"), "Release"));
        project.addElement(ModelElement.create(ModelElementId.fromString("other"), "Track"));
        return project;
    }

    private static ChangePackage retitle(String elementId, String title) {
        return new ChangePackage(
                List.of(new AttributeOperation(ModelElementId.fromString(elementId), "title", null, title)), LOG);
    }

    /** Counts the bytes a reader takes, so "stops before the snapshot" is measured and not argued. */
    private static final class Counting extends InputStream {

        private final ByteArrayInputStream delegate;
        int read;

        Counting(byte[] bytes) {
            this.delegate = new ByteArrayInputStream(bytes);
        }

        @Override
        public int read() {
            int b = delegate.read();
            if (b >= 0) {
                read++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            int n = delegate.read(b, off, len);
            if (n > 0) {
                read += n;
            }
            return n;
        }

        @Override
        public long skip(long n) {
            long skipped = delegate.skip(n);
            read += (int) skipped;
            return skipped;
        }
    }

    /**
     * Delegates to a real codec and records which question the provider asked.
     *
     * <p>The claim being tested is not "the prefix read works" — the byte count above covers that — but "the
     * provider uses it". Those are different failures: a provider left on {@code metadataOf} is correct, green
     * on every row assertion, and still fetches 285 MB per version.
     */
    private static final class WhichPath implements VersionCodec {

        private final VersionCodec base;
        int prefixReads;
        int wholeBlobReads;

        WhichPath(VersionCodec base) {
            this.base = base;
        }

        void reset() {
            prefixReads = 0;
            wholeBlobReads = 0;
        }

        @Override
        public Optional<ChangePackage> changePackageOf(String projectId, InputStream data) throws IOException {
            prefixReads++;
            return base.changePackageOf(projectId, data);
        }

        @Override
        public Version metadataOf(String projectId, byte[] data) {
            wholeBlobReads++;
            return base.metadataOf(projectId, data);
        }

        @Override
        public byte[] encode(String projectId, Version version) {
            return base.encode(projectId, version);
        }

        @Override
        public void encodeTo(java.io.OutputStream out, String projectId, Version version) throws IOException {
            base.encodeTo(out, projectId, version);
        }

        @Override
        public Version decode(String projectId, byte[] data) {
            return base.decode(projectId, data);
        }

        @Override
        public String branchOf(String projectId, byte[] data) {
            return base.branchOf(projectId, data);
        }

        @Override
        public boolean shouldReencode(String projectId, byte[] data) {
            return base.shouldReencode(projectId, data);
        }

        @Override
        public long sizeOf(String projectId, Version version) throws IOException {
            return base.sizeOf(projectId, version);
        }
    }

    /** Counts version reads, so "bounded at the walk" is observable rather than argued. */
    private static final class CountingProvider implements PersistenceProvider {

        private final InMemoryPersistenceProvider delegate = new InMemoryPersistenceProvider();
        int reads;

        @Override
        public Version version(String projectId, VersionId id) {
            reads++;
            return delegate.version(projectId, id);
        }

        @Override
        public boolean hasProject(String projectId) {
            return delegate.hasProject(projectId);
        }

        @Override
        public List<String> projectIds() {
            return delegate.projectIds();
        }

        @Override
        public void createProject(String projectId, Version root) {
            delegate.createProject(projectId, root);
        }

        @Override
        public void append(String projectId, Version version) {
            delegate.append(projectId, version);
        }

        @Override
        public void remove(String projectId, VersionId id) {
            delegate.remove(projectId, id);
        }

        @Override
        public void deleteProject(String projectId) {
            delegate.deleteProject(projectId);
        }

        @Override
        public List<Version> versions(String projectId) {
            return delegate.versions(projectId);
        }

        @Override
        public int versionCount(String projectId) {
            return delegate.versionCount(projectId);
        }

        @Override
        public List<Branch> branches(String projectId) {
            return delegate.branches(projectId);
        }

        @Override
        public Branch branch(String projectId, String name) {
            return delegate.branch(projectId, name);
        }

        @Override
        public void addBranch(String projectId, Branch branch) {
            delegate.addBranch(projectId, branch);
        }

        @Override
        public void setBranchHead(String projectId, String branchName, VersionId head) {
            delegate.setBranchHead(projectId, branchName, head);
        }
    }
}
