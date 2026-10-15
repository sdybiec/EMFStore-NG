package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.ByteBackedProject;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.VersionId;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.util.Optional;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The snapshot cache holds the blob, so a resolve pays neither a fetch nor a materialisation</b> — ADR 0017
 * §5.2's "four-fold improvement", landed, and the invariants it rests on.
 *
 * <h2>Why the blob and not the capability alone</h2>
 *
 * <p>The engine probes the outermost provider for {@link LazySnapshotReads}, so a cache in front of a
 * lazy-capable store used to make every resolve materialise the project. Merely forwarding the capability fixes
 * that and replaces the memory hit with a fresh {@code SELECT data} per resolve — measured at 2 to 18 times the
 * time with H2 in process, so with the I/O free ({@code WhatAResolveCostsByProviderTest}). Caching the bytes
 * costs neither, and ADR 0017 §5.2 predicted it would <em>reduce</em> residency, because the graph is larger
 * than its blob. ADR 0017 said "about four times"; measured on this codec it is <b>7.9 to 10.7 times</b>
 * ({@code HowMuchBiggerAGraphIsThanItsBlobTest}).
 *
 * <h2>The invariant the whole thing rests on, which was an argument until here</h2>
 *
 * <p>One cached array is now read by every project resolved from that version. ADR 0017 §5.3 argues this is
 * sound because a stored blob is written once and never edited, and {@code copy()} shares the base while
 * duplicating the overlay. <b>That argument is now a test</b>: two projects over one cached blob, both mutated,
 * neither seeing the other, and the array unchanged afterwards.
 *
 * <p>It matters because of how the engine reads the snapshot. {@code VersioningEngine.baseStateOf} takes the
 * state with {@code stateOwned()} — the <em>no-copy</em> read — which is safe only because what it is handed was
 * built for it. Handing back the cached snapshot itself would alias one mutable project into every concurrent
 * resolve of that version, and the symptom would be one resolve seeing another's uncommitted edits.
 */
class TheCacheHoldsTheBlobTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final ModelElementId OTHER = ModelElementId.fromString("other");
    private static final LogMessage LOG = new LogMessage("tester", Instant.EPOCH, "blob cache");
    private static int dbSeq;

    @Nested
    class Two_projects_over_one_cached_blob {

        @Test
        void are_different_objects_and_neither_sees_the_other() {
            Fixture fx = fixture();

            Project first = fx.lazyState();
            Project second = fx.lazyState();

            assertNotSame(first, second, "every caller must get its own project over the shared bytes");

            // Mutated the way a replay mutates a resolved base, rather than through the attribute map, which a
            // read hands back immutable.
            setTitle("edited by the first").apply(first);
            assertNull(second.elementForReading(BOOK).attributes().get("title"),
                    "the second project saw the first's edit, so they share an overlay — this is the aliasing "
                            + "that baseStateOf's stateOwned() read cannot defend against");

            second.removeElement(OTHER);
            assertTrue(first.contains(OTHER),
                    "the first project lost an element the second removed, so the tombstones are shared too");
        }

        @Test
        void leave_the_cached_bytes_untouched() {
            Fixture fx = fixture();
            byte[] before = bytesOf(fx.lazyState()).clone();

            Project mutated = fx.lazyState();
            setTitle("edited").apply(mutated);
            mutated.removeElement(OTHER);

            assertArrayEquals(before, bytesOf(fx.lazyState()),
                    "a mutation reached the cached blob, so ADR 0017 §5.3's premise — a stored blob is written "
                            + "once and never edited — does not hold of this path");
        }
    }

    @Nested
    class The_budget {

        @Test
        void counts_the_blob_the_entry_actually_retains() {
            Fixture fx = fixture();
            assertEquals(0, fx.cache.stats().residentBytes(), "nothing should be resident before the first read");

            Project state = fx.lazyState();
            long blob = bytesOf(state).length;

            assertEquals(blob, fx.cache.stats().residentBytes(),
                    "the entry is weighed at something other than the bytes it holds, so residentBytes — the "
                            + "gauge an operator sizes the heap against — no longer means what it says");
            assertEquals(1, fx.cache.stats().entries());
        }

        @Test
        void serves_the_second_read_from_memory() {
            Fixture fx = fixture();
            fx.lazyState();
            long missesAfterFirst = fx.cache.stats().misses();

            fx.lazyState();

            assertEquals(missesAfterFirst, fx.cache.stats().misses(),
                    "the second lazy read missed, so the blob is being re-fetched and this caches nothing");
            assertTrue(fx.cache.stats().hits() > 0, "and nothing was recorded as a hit");
        }
    }

    /**
     * <b>Eviction reclaims nothing while a reader is alive, and that is a property to know rather than a bug.</b>
     *
     * <p>A {@code SnapshotIndex} holds its {@code byte[]} with a strong final field and a {@code BlobBackedProject}
     * holds the index, so evicting the entry drops the <em>cache's</em> reference and ordinary reachability keeps
     * the array alive for as long as anything reads through it. There is no fault mode here — the question
     * "or does the reader fault?" has no answer in Java — but there is an accounting consequence: under pressure
     * the cache can evict its whole working set, report the bytes freed, and free nothing.
     *
     * <p>So {@code residentBytes} is a floor on memory held, not a bound, whenever readers are in flight. That is
     * what {@code docs/snapshot-cache.md} now tells an operator, and this is the case that makes it true rather
     * than asserted.
     */
    @Nested
    class After_an_eviction {

        @Test
        void a_live_reader_still_reads_and_the_gauge_says_the_bytes_went() {
            Fixture fx = fixture();
            Project reader = fx.lazyState();
            long resident = fx.cache.stats().residentBytes();
            assertTrue(resident > 0, "nothing was resident, so there is nothing to evict");

            fx.cache.invalidate(fx.projectId, fx.head);

            assertEquals(0, fx.cache.stats().residentBytes(),
                    "the gauge did not drop, so an operator watching it cannot see an eviction happen");
            assertNull(fx.cache.lazySnapshot(fx.projectId, fx.head), "the entry should be gone");
            assertTrue(reader.contains(BOOK),
                    "the live reader stopped working after its entry was evicted — the blob must stay reachable "
                            + "through the project that reads it");
            assertTrue(bytesOf(reader).length > 0, "and its bytes must still be there");
        }
    }

    /**
     * <b>What the hit ratio counts, after the blob became the thing a resolve reads.</b>
     *
     * <p>The gauge an operator sizes a budget from reported <b>0.49</b> for a hot-head resolve that was being
     * served entirely from memory. Nothing was slow and nothing was wrong with the cache: the resolve walk asks
     * {@code carriesSnapshot} of the snapshot-bearing version on every pass, that question
     * {@linkplain CachingPersistenceProvider#carriesSnapshot deliberately admits nothing on a miss}, and once
     * the lazy read replaced the eager one nothing else admitted that version as a decoded entry either. So a
     * probe that could never be served counted a miss per resolve, for ever.
     *
     * <p>It was caught by {@code SnapshotCacheBenchmarkTest}, which is <b>behind the {@code vellum.bench}
     * gate</b> — a guard that only a benchmark run can see, for a number an operator reads in production. This
     * class is the ungated half of it.
     */
    @Nested
    class What_the_hit_ratio_counts {

        @Test
        void a_probe_that_will_not_admit_on_a_miss_is_not_counted_as_one() {
            JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
            BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
            CachingPersistenceProvider provider = new CachingPersistenceProvider(jdbc, cache);
            VersioningEngine engine = new VersioningEngine(provider, 25);
            String projectId = "hitratio-" + (++dbSeq);
            VersionId head = engine.share(projectId, bookProject(), LOG).id();
            for (int v = 0; v < 3; v++) {
                head = engine.commit(projectId, Branch.DEFAULT,
                        new com.humanfactor.emf.repository.change.ChangePackage(
                                java.util.List.of(setTitle("t" + v)), LOG), LOG).id();
            }

            engine.resolve(projectId, head); // warms every version this resolve touches
            long missesWhenWarm = cache.stats().misses();
            long hitsWhenWarm = cache.stats().hits();
            for (int i = 0; i < 4; i++) {
                engine.resolve(projectId, head);
            }
            long hits = cache.stats().hits() - hitsWhenWarm;
            long misses = cache.stats().misses() - missesWhenWarm;

            // Deltas, not the cumulative ratio, and deliberately: the warming resolve's own misses are real and
            // belong in the lifetime figure. What must be true is that a resolve of an already-resident version
            // records nothing but hits -- and the defect this guards made it record one miss per resolve, for
            // ever, which took the hot-head ratio in SnapshotCacheBenchmarkTest to 0.49.
            assertTrue(hits > 0, "the warm resolves recorded no hits at all, so they read nothing through "
                    + "the cache and this measures some other arrangement");
            assertEquals(0, misses,
                    "a resolve answered entirely from memory recorded a miss, so hit_ratio understates the "
                            + "cache and an operator reading it would grow a budget that is already large enough");
            assertEquals(1.0, hits / (double) (hits + misses), 1e-9,
                    "the hit ratio over the warm resolves alone must be exactly 1");
        }

        @Test
        void peeking_does_not_move_either_counter() {
            Fixture fx = fixture();
            long hits = fx.cache.stats().hits();
            long misses = fx.cache.stats().misses();

            assertNull(fx.cache.peek(fx.projectId, fx.head), "nothing is resident yet, so this is a probe of air");

            assertEquals(hits, fx.cache.stats().hits(), "a peek was counted as a hit");
            assertEquals(misses, fx.cache.stats().misses(), "a peek was counted as a miss");
        }
    }

    @Nested
    class An_opted_out_project {

        @Test
        void never_becomes_resident_as_bytes_either() {
            JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
            BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
            CachingPersistenceProvider provider = new CachingPersistenceProvider(jdbc, cache)
                    .withCachePolicy(projectId -> false); // every project opted out
            Fixture fx = history(jdbc, provider, cache);

            Optional<Snapshot> lazily = provider.lazySnapshotAt(fx.projectId, fx.head);

            assertTrue(lazily.isPresent(), "an opted-out project must still resolve through its bytes");
            assertEquals(0, cache.stats().residentBytes(),
                    "an encryption-sensitive tenant's bytes became resident here, which is the residency its "
                            + "opt-out exists to prevent — plaintext is plaintext whether decoded or not");
            assertEquals(0, cache.stats().entries());
        }
    }

    // ---- fixture -------------------------------------------------------------------------------------------

    private record Fixture(String projectId, VersionId head, CachingPersistenceProvider provider,
                           BoundedSnapshotCache cache) {

        /** A fresh project over the cached blob, the way {@code baseStateOf} takes it. */
        Project lazyState() {
            Optional<Snapshot> lazily = provider.lazySnapshotAt(projectId, head);
            assertTrue(lazily.isPresent(), "the store should serve a lazy snapshot for the head");
            return lazily.get().stateOwned();
        }
    }

    private static Fixture fixture() {
        JdbcPersistenceProvider jdbc = new JdbcPersistenceProvider(freshDatabase());
        BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
        return history(jdbc, new CachingPersistenceProvider(jdbc, cache), cache);
    }

    /**
     * Shares a project and commits past nothing: the head IS the root snapshot here, deliberately. The question
     * is what the cache does with a blob, not how deep a replay is, and the root is the one version certain to
     * carry a snapshot.
     */
    private static Fixture history(JdbcPersistenceProvider jdbc, CachingPersistenceProvider provider,
                                   BoundedSnapshotCache cache) {
        VersioningEngine engine = new VersioningEngine(jdbc, 25);
        String projectId = "blobcache-" + (++dbSeq);
        VersionId head = engine.share(projectId, bookProject(), LOG).id();
        assertTrue(jdbc.readsSnapshotsLazily(), "the store must be serving lazy reads for this to measure them");
        return new Fixture(projectId, head, provider, cache);
    }

    private static byte[] bytesOf(Project state) {
        assertTrue(state instanceof ByteBackedProject, "expected a byte-backed project, got " + state.getClass());
        return ((ByteBackedProject) state).bytes();
    }

    private static DataSource freshDatabase() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:blobcache-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static AbstractOperation setTitle(String value) {
        return new AttributeOperation(BOOK, "title", null, value);
    }

    private static InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        p.addElement(ModelElement.create(OTHER, "Chapter"));
        return p;
    }
}
