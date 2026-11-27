package com.humanfactor.emf.repository.it.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.LazySnapshotReads;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The resolve's walk finds the nearest snapshot by reading a column, and so never decodes the version that
 * carries it (ADR 0017 phase 8).
 *
 * <h2>What was wrong, and why phase 6 did not fix it</h2>
 *
 * <p>Phase 6 gave {@code resolve} a base read out of the stored bytes: a {@code BlobBackedProject} over an
 * immutable blob instead of an {@code InMemoryProject} of the whole library. The measurement said 5 resident
 * elements of 200, and that measurement was true.
 *
 * <p>It was also not the peak. The walk that <em>found</em> the snapshot held a decoded {@code Version} and
 * tested {@code cursor.hasSnapshot()}, so the version it stopped on — the one carrying the snapshot, every
 * time, by definition — had already been fetched and decoded. A resolve therefore materialised the whole
 * project, discovered it need not have, dropped it, and read the same bytes lazily. Nothing in a version row's
 * columns said whether its blob carried a snapshot, so there was no cheaper way to ask; ADR 0017 §9 recorded
 * that as a decision left open rather than taking it quietly.
 *
 * <p>{@code versions.has_snapshot} is that column, and {@code PersistenceProvider.carriesSnapshot} is the
 * question. The walk now asks before it fetches.
 *
 * <h2>How this is tested</h2>
 *
 * <p>By counting which versions get decoded, against a real H2 database and the real engine. Both arms are
 * here: the walk as it is, and the walk as it was — reproduced by answering {@code carriesSnapshot} the old
 * way, through a decode — so the difference is attributed to the ordering rather than asserted of it. The two
 * arms must agree on the state they produce, which is the only thing that makes the cheaper one worth having.
 */
@DisplayNameGeneration(DisplayNameGenerator.ReplaceUnderscores.class)
class TheWalkAsksAColumnTest {

    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "test");

    /** Small enough to be quick, large enough that a whole-project decode is not lost in the noise. */
    private static final int ELEMENTS = 4_000;

    /** So the snapshot lands at v5 and there is a replay chain above it that is not empty. */
    private static final int INTERVAL = 5;

    private static final int COMMITS = 8;

    private static int dbSeq;

    @Nested
    class The_walk {

        @Test
        void never_decodes_the_version_that_carries_the_snapshot() {
            Fixture f = seeded();
            List<String> decoded = new ArrayList<>();
            List<String> asked = new ArrayList<>();
            VersioningEngine engine = new VersioningEngine(counting(f.provider, decoded, asked), INTERVAL);

            engine.resolve(f.project, f.target);

            assertFalse(decoded.contains(f.snapshot.value()),
                    "the walk decoded " + f.snapshot + ", which carries the whole project — that is the "
                            + "peak phase 6 left behind. Decoded: " + decoded);
            assertEquals(List.of("v8", "v7", "v6"), decoded,
                    "and it decoded exactly the versions whose change packages it replays, newest first");
            assertEquals(List.of("v8", "v7", "v6", "v5"), asked,
                    "having asked the column of each of them and of the one it stopped on");
        }

        @Test
        void whereas_the_walk_it_replaces_decoded_exactly_that_one_more() {
            Fixture f = seeded();
            List<String> decoded = new ArrayList<>();
            PersistenceProvider counted = counting(f.provider, decoded, new ArrayList<>());

            asPhaseSixDid(counted, f.project, f.target);

            assertTrue(decoded.contains(f.snapshot.value()),
                    "the old walk had to decode " + f.snapshot + " to learn that it carries a snapshot");
            assertEquals(List.of("v8", "v7", "v6", "v5"), decoded,
                    "one decode more than the column needs, and it is the expensive one");
        }

        /** The only thing that makes the cheaper walk worth having. */
        @Test
        void and_both_arms_resolve_to_the_same_state() {
            Fixture f = seeded();
            Project viaColumn = new VersioningEngine(f.provider, INTERVAL).resolve(f.project, f.target);
            Project viaDecode = asPhaseSixDid(f.provider, f.project, f.target);

            assertEquals(ProjectDigest.of(viaDecode), ProjectDigest.of(viaColumn),
                    "the walk changed which rows are read, not what the replay lands on");
        }
    }

    @Nested
    class And_the_blob_is_still_the_authority {

        /**
         * A column that says "no snapshot" where the blob says otherwise costs a fetch, not an answer.
         *
         * <p><b>This is the bug the first version of phase 8 shipped with, and it is why the loop reads
         * {@code hasSnapshot()} off the version it fetched anyway.</b> That version trusted the column alone:
         * ask, and on "no" fetch, append to the replay, step to the parent. Handed a provider whose
         * {@code carriesSnapshot} answered {@code false} for a snapshot-bearing root, it stepped to a null
         * parent, asked again, got {@code false} again, fetched the same version again — and appended it to the
         * replay list until the fork died of {@code Java heap space}. A resolve looping until the heap goes, on
         * a repository whose only fault is a column that disagrees with its blob.
         *
         * <p>It was caught by {@code WhoTheResolvedBaseIsCopiedForTest}, whose provider double answers
         * {@code false} to every boolean-returning method because it was written before this method existed and
         * has no opinion about it. A test about deep-copying a snapshot, three slices old, failed the build.
         * That is the second time in this ADR that an unrelated harness found the defect — the first was the
         * torture oracle in phase 6 — and both times for the same underlying reason: a seam added under an
         * interface that other code already implements.
         */
        @Test
        void a_column_that_lies_costs_a_fetch_and_not_a_wrong_answer() {
            Fixture f = seeded();
            String honest = ProjectDigest.of(
                    new VersioningEngine(f.provider, INTERVAL).resolve(f.project, f.target));

            PersistenceProvider lying = alwaysSayingNo(f.provider);
            Project resolved = new VersioningEngine(lying, INTERVAL).resolve(f.project, f.target);

            assertEquals(honest, ProjectDigest.of(resolved),
                    "the walk must fall back on the blob rather than walk past the snapshot");
        }

        /**
         * And a history that never reaches a snapshot is refused, with the version named.
         *
         * <p>The other half of the same lesson. {@code share} always snapshots the root, so this state is
         * corrupt and cannot arise from this engine's own writes — which is exactly why it must not be a loop:
         * the useful behaviour when an invariant is already broken is to say which row broke it.
         */
        @Test
        void and_a_history_that_reaches_no_snapshot_is_refused_rather_than_walked_forever()
                throws SQLException {
            Fixture f = seeded();
            // Corrupt every row's snapshot, column and blob alike, which is the only way to reach the state.
            try (Connection c = f.dataSource.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET has_snapshot = FALSE");
            }
            PersistenceProvider noSnapshotsAnywhere = alwaysSayingNo(f.provider);

            IllegalStateException refused = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalStateException.class,
                    () -> new VersioningEngine(withoutSnapshots(noSnapshotsAnywhere), INTERVAL)
                            .resolve(f.project, f.target));

            assertTrue(refused.getMessage().contains("v0"),
                    "the refusal should name the parentless version: " + refused.getMessage());
        }
    }

    @Nested
    class The_column {

        @Test
        void says_of_every_version_what_its_blob_says() {
            Fixture f = seeded();
            for (Version version : f.provider.versions(f.project)) {
                assertEquals(version.hasSnapshot(), f.provider.carriesSnapshot(f.project, version.id()),
                        "has_snapshot of " + version.id() + " disagrees with the blob it copies");
            }
        }

        /**
         * And it answers with every blob destroyed, which is what reading no blob means (Sonoteca D-1028).
         *
         * <p>The counting provider these tests use sees calls made on the provider, and a provider falling back
         * to its blob calls its own {@code version()}, which no proxy sees. So a column that quietly fell back on
         * every row would pass the counted tests above; it cannot pass this one.
         */
        @Test
        void answers_with_every_blob_unreadable() throws SQLException {
            Fixture f = seeded();
            List<Version> all = f.provider.versions(f.project);
            try (Connection c = f.dataSource.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET data = X'00'");
            }
            for (Version version : all) {
                assertEquals(version.hasSnapshot(), f.provider.carriesSnapshot(f.project, version.id()),
                        "has_snapshot of " + version.id() + " from the column alone");
            }
        }

        /**
         * And a row written before the column existed answers from its blob.
         *
         * <p>Simulated the way D-207's own test simulates it: by nulling the column on rows this build wrote,
         * which is exactly the state an upgraded database is in — the DDL adds the column, nothing backfills
         * it, every existing row has it null.
         *
         * <p><b>This is the test that catches the {@code wasNull} mistake</b>, which is the one error this
         * column can make that nothing else would show. {@code rs.getBoolean} returns {@code false} for SQL
         * NULL, so a read that forgot to ask {@code wasNull} would report every pre-upgrade snapshot as "no
         * snapshot" — and the walk would then step straight past it to an older one. Still correct, because
         * the root always snapshots; just slower, and silently so.
         */
        @Test
        void and_a_null_means_ask_the_blob_rather_than_no() throws SQLException {
            Fixture f = seeded();
            String before = ProjectDigest.of(
                    new VersioningEngine(f.provider, INTERVAL).resolve(f.project, f.target));

            try (Connection c = f.dataSource.getConnection(); Statement s = c.createStatement()) {
                s.executeUpdate("UPDATE versions SET has_snapshot = NULL");
            }

            assertTrue(f.provider.carriesSnapshot(f.project, f.snapshot),
                    "a null column on a snapshot-bearing row must read as a snapshot, not as a false");
            for (Version version : f.provider.versions(f.project)) {
                assertEquals(version.hasSnapshot(), f.provider.carriesSnapshot(f.project, version.id()),
                        "and the fallback must agree with the blob for " + version.id());
            }
            assertEquals(before,
                    ProjectDigest.of(new VersioningEngine(f.provider, INTERVAL).resolve(f.project, f.target)),
                    "and a resolve across an upgraded database lands on the same state");
        }
    }

    @Nested
    class And_what_it_saves {

        /**
         * A whole project's worth of allocation per resolve, reported rather than asserted against a threshold.
         *
         * <p>Measured with {@code getThreadAllocatedBytes}, for the reason {@code WhoTheResolvedBaseIsCopiedFor}
         * gives: it counts what the thread asked the allocator for, which is the question, and a threshold on
         * it would be a machine-specific number pretending to be a claim. The assertion is the shape — the old
         * walk allocates one whole project more than the new one, over the same database and the same replay.
         *
         * <p><b>This is allocation rate, not peak, and the two are different claims.</b> The peak claim is the
         * test above: the old walk <em>retained</em> an {@code InMemoryProject} of the whole library as its
         * loop cursor, and the new one never builds one. What this measures is the garbage, and it is worth
         * measuring separately because the lazy path is not free of it: building the span index decodes every
         * element with the real readers and drops it (phase 1 chose that deliberately, so that there is one
         * reader of the format rather than two), so <em>asking</em> allocates about a project's worth too —
         * transiently, retaining 16 bytes an element. Hence the ratio here is about 2 and not about 100.
         *
         * <h2>Why the magnitude is printed and only the direction is asserted</h2>
         *
         * <p>This asserted {@code withDecode > withColumn + 100 bytes per element}, and <b>a Windows
         * {@code mvn clean install} failed on it</b> — not because the lazy walk had stopped working, but
         * because the baseline moved under it. The same test, same commit, two machines:
         *
         * <pre>
         *   Linux, JDK 21     asking   668,312 (167/el)   decoding 1,209,632 (302/el)   diff 541,320
         *   Windows           asking 1,593,392 (398/el)   decoding 1,767,888 (441/el)   diff 174,496
         * </pre>
         *
         * <p>The <em>asking</em> arm allocated <b>2.4× more</b> there. That arm is the one made of short-lived
         * index objects — exactly what escape analysis removes when the JIT gets to it and keeps when it does
         * not — so its figure is a property of the JVM and the moment, not of this repository. The difference
         * between two such figures is a worse number still, and a threshold on it was the javadoc's own
         * "machine-specific number pretending to be a claim" written into an assertion two paragraphs below
         * the sentence warning against it.
         *
         * <p>So the asserted claim is in two parts, neither of which is a size. <b>The direction</b>: decoding
         * to ask allocates strictly more than asking, which held on both machines. And <b>the decode count</b>,
         * which is what the byte threshold was reaching for all along — the extra allocation is one decode of
         * one version, and which version it is can be asserted exactly. The old arm decodes the
         * snapshot-carrying version and the new one does not, so the printed difference is attributable to
         * that decode rather than to whatever the JIT did with the index pass this morning.
         *
         * <p>The counting pass runs <b>beside</b> the measured one rather than inside it, because the proxy and
         * its two lists allocate too, and a measurement that included them would be measuring the instrument.
         * {@code The_walk} asserts the same counts as a property of the walk; here they are the attribution of
         * a number, which is why they are repeated rather than cited.
         */
        @Test
        void the_decode_of_a_whole_project_per_resolve() {
            Fixture f = seeded();
            VersioningEngine engine = new VersioningEngine(f.provider, INTERVAL);
            for (int i = 0; i < 2; i++) { // warm both paths, so neither figure is a class-loading artefact
                engine.resolve(f.project, f.target);
                asPhaseSixDid(f.provider, f.project, f.target);
            }

            long withColumn = allocatedBy(() -> engine.resolve(f.project, f.target));
            long withDecode = allocatedBy(() -> asPhaseSixDid(f.provider, f.project, f.target));

            // The same two arms again, over a counting provider, so that the bytes above have a cause. Not
            // inside the measurement: the proxy allocates, and an instrument that shows up in its own reading
            // is the thing WhoTheResolvedBaseIsCopiedFor warns about.
            List<String> askingDecoded = new ArrayList<>();
            List<String> decodingDecoded = new ArrayList<>();
            new VersioningEngine(counting(f.provider, askingDecoded, new ArrayList<>()), INTERVAL)
                    .resolve(f.project, f.target);
            asPhaseSixDid(counting(f.provider, decodingDecoded, new ArrayList<>()), f.project, f.target);

            System.out.printf("%n==== resolve's walk, %,d elements, replay depth %d ====%n"
                            + "  asking has_snapshot  allocates %,d bytes (%,d per element)%n"
                            + "  decoding to ask      allocates %,d bytes (%,d per element)%n"
                            + "  the difference       %,d bytes, which is one decoded project%n"
                            + "  ratio                %.1fx  (rate, not peak -- see the javadoc)%n",
                    ELEMENTS, COMMITS - INTERVAL,
                    withColumn, withColumn / ELEMENTS,
                    withDecode, withDecode / ELEMENTS,
                    withDecode - withColumn,
                    (double) withDecode / Math.max(1, withColumn));

            assertTrue(withDecode > withColumn,
                    "decoding to ask should allocate strictly more than asking a column: "
                            + withDecode + " vs " + withColumn + ". The magnitude is not asserted and the "
                            + "javadoc says why -- the asking arm's own figure moved 2.4x between two "
                            + "machines on the same commit -- so this is the part of the claim that is "
                            + "about the code rather than about the JVM");

            // And the cause of that difference, counted rather than weighed: one decode, of the version the
            // snapshot is on. This is the assertion the byte threshold was standing in for, and unlike a byte
            // figure it is the same on every machine and every JVM.
            assertEquals(List.of("v8", "v7", "v6"), askingDecoded,
                    "asking the column decodes the versions it replays and not the one it stops on");
            assertEquals(List.of("v8", "v7", "v6", "v5"), decodingDecoded,
                    "decoding to ask decodes exactly one more, and it is the one carrying the whole project");
            assertEquals(askingDecoded.size() + 1, decodingDecoded.size(),
                    "so the printed difference above is one decoded project rather than measurement noise");
        }

        private long allocatedBy(Runnable work) {
            com.sun.management.ThreadMXBean threads =
                    (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long id = Thread.currentThread().getId();
            long before = threads.getThreadAllocatedBytes(id);
            work.run();
            return threads.getThreadAllocatedBytes(id) - before;
        }
    }

    // ---- fixture ---------------------------------------------------------------

    /** A seeded project, its target version, and the version between it and the root that holds a snapshot. */
    private record Fixture(DataSource dataSource, JdbcPersistenceProvider provider, String project,
                           VersionId target, VersionId snapshot) {
    }

    /**
     * The in-memory databases this test opened, shut down after each one.
     *
     * <p><b>Not housekeeping — this was a real failure.</b> {@code DB_CLOSE_DELAY=-1} keeps an H2 in-memory
     * database alive for the life of the JVM whether or not anything holds a connection, which is what makes
     * the pattern work for a test that reconnects. Surefire runs this whole module in one fork, so six seeded
     * projects' worth of snapshot blobs stayed resident alongside every other test's, and the fork died of
     * {@code Java heap space} — a test exhausting a heap while measuring a change about exhausting heaps.
     */
    private final List<DataSource> opened = new ArrayList<>();

    @AfterEach
    void releaseTheDatabases() throws SQLException {
        for (DataSource ds : opened) {
            try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
                s.execute("SHUTDOWN");
            }
        }
        opened.clear();
    }

    private Fixture seeded() {
        DataSource ds = freshDatabase();
        opened.add(ds);
        JdbcPersistenceProvider provider = new JdbcPersistenceProvider(ds);
        VersioningEngine engine = new VersioningEngine(provider, INTERVAL);
        String project = "walked";

        engine.share(project, withElements(ELEMENTS), LOG);
        VersionId target = null;
        VersionId snapshot = null;
        for (int i = 1; i <= COMMITS; i++) {
            Version appended = engine.commit(project, Branch.DEFAULT, setTitle("t" + i), LOG);
            if (appended.hasSnapshot()) {
                snapshot = appended.id();
            }
            target = appended.id();
        }
        if (snapshot == null) {
            throw new IllegalStateException("no snapshot landed above the root, so the walk is trivial");
        }
        return new Fixture(ds, provider, project, target, snapshot);
    }

    /**
     * The real provider, wrapped so that its reads are recorded and, optionally, so that
     * {@code carriesSnapshot} is answered the way the predecessor of this walk answered it.
     *
     * <p>A proxy for {@code VersionHeaderReadsNoProjectTest}'s reason — the provider is final, as it should be,
     * and un-finalising production code to let a test watch it would be the test changing what it measures.
     * Both interfaces are proxied, so the lazy base read of phase 6 still engages: what differs between the two
     * arms is the walk and nothing else.
     *
     */
    private static PersistenceProvider counting(PersistenceProvider real, List<String> decoded,
                                                List<String> asked) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class, LazySnapshotReads.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("version") && args != null && args.length == 2) {
                        decoded.add(((VersionId) args[1]).value());
                    } else if (method.getName().equals("carriesSnapshot")) {
                        asked.add(((VersionId) args[1]).value());
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    /**
     * The real provider with {@code carriesSnapshot} forced to {@code false} — the shape of the double that
     * found the loop, made explicit here so that this property does not depend on another test's accident.
     */
    private static PersistenceProvider alwaysSayingNo(PersistenceProvider real) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class, LazySnapshotReads.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("carriesSnapshot")) {
                        return false;
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    /** And with the blobs' snapshots stripped too, so that nothing in the history carries one. */
    private static PersistenceProvider withoutSnapshots(PersistenceProvider real) {
        return (PersistenceProvider) Proxy.newProxyInstance(
                PersistenceProvider.class.getClassLoader(),
                new Class<?>[] {PersistenceProvider.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("version") && args != null && args.length == 2) {
                        Version v = real.version((String) args[0], (VersionId) args[1]);
                        return new Version(v.id(), v.branch(), v.sequence(), v.previous(), v.mergedFrom(),
                                v.changePackage(), null, v.historyChain());
                    }
                    try {
                        return method.invoke(real, args);
                    } catch (InvocationTargetException thrownByTheProvider) {
                        throw thrownByTheProvider.getCause();
                    }
                });
    }

    /**
     * The walk as phase 6 left it, written out here because it no longer exists in production.
     *
     * <p>A copy, and frozen as one: it is the historical comparison the figures above are against, so it is
     * better that it cannot drift with {@code resolve} than that it tracks it. Two things are deliberately
     * identical to the real thing — the lazy base read of phase 6, so that the only difference between the
     * arms is the walk, and the forward replay, so that both arms must land on the same state.
     *
     * <p>Its single defect is the one line that matters: it holds a decoded {@code Version} as its cursor, so
     * the row it stops on has been fetched and decoded before anything decides it is the snapshot. On a
     * 44,400-file library that line is the whole project in heap.
     */
    private static Project asPhaseSixDid(PersistenceProvider provider, String projectId, VersionId target) {
        List<Version> replay = new ArrayList<>();
        Version cursor = provider.version(projectId, target);
        while (!cursor.hasSnapshot()) {
            replay.add(cursor);
            cursor = provider.version(projectId, cursor.previous());
        }
        Project state = null;
        if (provider instanceof LazySnapshotReads) {
            java.util.Optional<com.humanfactor.emf.repository.version.Snapshot> lazily =
                    ((LazySnapshotReads) provider).lazySnapshotAt(projectId, cursor.id());
            if (lazily.isPresent()) {
                state = lazily.get().stateOwned();
            }
        }
        if (state == null) {
            state = cursor.snapshot().state();
        }
        java.util.Collections.reverse(replay);
        for (Version v : replay) {
            v.changePackage().apply(state);
        }
        return state;
    }

    /**
     * A floor on what one decoded copy of the seeded project costs, so the allocation claim is a claim about a
     * project rather than a tuned constant: one {@code ModelElement} with one attribute whose value is a string
     * of about fifty characters cannot be built in under a hundred bytes.
     */
    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:walk-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static InMemoryProject withElements(int count) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < count; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e" + i), "Track");
            e.setAttribute("title", "A track title of a realistic length, number " + i);
            project.addElement(e);
        }
        return project;
    }

    private static ChangePackage setTitle(String title) {
        return new ChangePackage(
                List.of(new AttributeOperation(ModelElementId.fromString("e0"), "title", null, title)), LOG);
    }

}
