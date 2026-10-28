package com.humanfactor.emf.repository.launch;

import com.humanfactor.emf.repository.api.PartitionRead;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.CacheStatsSource;
import com.humanfactor.emf.repository.server.persistence.SnapshotCache;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.partition.PartitionScopedReads;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.CachingProviderFactory;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.LazySnapshotReads;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Partition-scoped reads through the snapshot cache, against a real PostgreSQL — the production shape.</b>
 *
 * <h2>Why this class exists</h2>
 *
 * Three things were each true separately and never together. {@link PostgresPartitionedReadIntegrationTest}
 * drives the <em>bare</em> {@link JdbcPersistenceProvider}. The H2 tests drive the bare provider too. And
 * {@code ServerLauncher} wraps every store it builds in {@code CachingProviderFactory.assemble(...)}, with
 * {@code vellum.cache.enabled} defaulting to {@code true} — so **no test ran a scoped read through the chain a
 * real node actually serves it from**, on any dialect. The ledger named "a caching decorator over a real
 * database" as one of three H2-only paths for several entries running; after
 * {@code TheStandaloneNodeTheLauncherActuallyBuildsTest} pinned the decorator over an in-memory delegate, this
 * was the only direction of that decorator left untested.
 *
 * <h2>The claim that is not obvious, and could have gone either way</h2>
 *
 * The decorator's own {@code readPartition} javadoc says the cache is a bonus — *"{@code lazySnapshotAt} may
 * answer from a held blob, and the partition is then read out of bytes already resident"*. That depends on
 * something the sentence does not state: the decorator returns {@code Snapshot.restored(held.state(), …)}, and
 * {@code state()} is the <em>copying</em> accessor. So every cache hit hands the reader a
 * {@code project.copy()}, and whether the saving survives rests entirely on {@link BlobBackedProject#copy()}
 * preserving blob-backing instead of materialising the graph.
 *
 * <p>It does — {@code copy()} is a copy constructor over the shared index with a fresh overlay — and that is
 * worth an assertion rather than a reading, because the failure is silent in exactly this feature's way: a
 * cache hit that materialised the snapshot would return **every correct member** while decoding the whole
 * project, which is the saving gone and no test the wiser. The fresh overlay per copy is the second half, and
 * it is what keeps two concurrent readers of different partitions from accumulating each other's residency.
 *
 * <p>Gated on {@code POSTGRES_URL} like its two siblings — <b>not</b> on {@code vellum.torture}, so the 18
 * gated methods the torture invariant counts are untouched by this file.
 */
@EnabledIfEnvironmentVariable(named = "POSTGRES_URL", matches = ".+")
class PostgresCachedPartitionedReadIntegrationTest {

    private static final String CONTAINMENT = "releases,contains";
    private static final String FRAGMENTING = "releases";
    private static final LogMessage LOG = new LogMessage("pg-it", Instant.ofEpochSecond(1), "cached-partition");
    private static final int RELEASES = 8;
    private static final int PER_RELEASE = 6;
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

    /**
     * The shape a shipped node serves from: the engine over the cached provider over Postgres. Nothing here is
     * surprising if the chain is right; the point is that until now nothing asserted the chain at all.
     */
    @Test
    void the_cached_provider_over_postgres_serves_a_scoped_read() {
        Fixture f = declared();

        assertTrue(f.provider instanceof PartitionScopedReads,
                "the decorator claims the probe, which is what lets the engine route into it");

        PartitionRead read = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("the production chain -- engine over cache over Postgres -- served no "
                        + "partition, although the bare provider on this same dialect does"));

        assertEquals(id("release-3"), read.root(), "asked by a track, answered with its release");
        assertEquals(PER_RELEASE + 1, read.size(), "the release and its six tracks");
        assertEquals(SNAPSHOT_ELEMENTS, read.snapshotElementCount(), "and the whole snapshot's size");
    }

    /**
     * <b>The cache is really in the path.</b> Asserted because it cannot be inferred: a cache is transparent, so
     * every assertion in the test above passes identically with the assembly bypassed. This is the same reason
     * {@code Node.cacheStats()} exists, and its javadoc records the cache's first tests being green that way.
     */
    @Test
    void the_second_read_is_a_cache_hit_so_the_cache_is_demonstrably_in_the_path() {
        Fixture f = declared();

        f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow();
        long missesAfterFirst = f.stats().misses();
        long hitsAfterFirst = f.stats().hits();

        f.engine.readPartition(f.projectId, f.head, id("r5-t1")).orElseThrow();

        assertTrue(f.stats().hits() > hitsAfterFirst,
                "the second scoped read of the same version must be served from the held blob; equal hit "
                        + "counts would mean the cache is constructed, correct, and not in this read path");
        assertEquals(missesAfterFirst, f.stats().misses(),
                "and it is not a second miss -- which is what a cache keyed wrongly would look like while "
                        + "still returning correct members");
    }

    /**
     * <b>The saving survives a cache hit, which is the claim this class was written for.</b> A hit hands back
     * {@code held.state()} — a {@code copy()} — so if {@link BlobBackedProject#copy()} materialised the graph,
     * the scoped read would still return every correct member while decoding the whole project on Postgres.
     * Checked at the seam rather than through the engine, for the reason the sibling class records: inspecting
     * the fixture's own project instead of the one the read used made an earlier version of this assertion pass
     * with {@code elementForReading} swapped for {@code element}.
     */
    @Test
    void a_cache_hit_still_leaves_the_rest_of_the_bytea_snapshot_undecoded() {
        Fixture f = declared();

        // First call: a miss that loads and holds the blob.
        f.lazy.lazySnapshotAt(f.projectId, f.head).orElseThrow();

        // Second call: the cache hit whose copy is under test.
        Snapshot hit = f.lazy.lazySnapshotAt(f.projectId, f.head).orElseThrow(
                () -> new AssertionError("the cached provider stopped serving a lazy snapshot on the hit path"));
        BlobBackedProject lazy = (BlobBackedProject) hit.stateOwned();
        assertEquals(0, lazy.residentElements(),
                "a cache hit must hand back a blob-backed copy with an empty overlay, not a materialised "
                        + "graph; BlobBackedProject.copy() preserving the index is the whole reason the "
                        + "decorator's 'gets the cache for free' claim holds");

        PartitionRead read = PartitionReadsOf(hit, f);
        assertEquals(PER_RELEASE + 1, read.size());

        assertEquals(0, lazy.residentElements(),
                "and the scoped read off a CACHED snapshot decoded nothing into the overlay either. Every "
                        + "assertion about the returned members would pass without this, and the saving the "
                        + "feature exists for would be gone on every node that runs the cache -- which is "
                        + "every shipped node, because the default is on");
    }

    /**
     * <b>A cache hit hands back an independent project, and this assertion exists because the first version of
     * it was vacuous.</b>
     *
     * <p>That version read two scoped reads off one cached blob and asserted neither showed up in the other's
     * overlay. It passed — and it still passed with the decorator's {@code held.state()} replaced by
     * {@code held.stateOwned()}, i.e. with the copy removed entirely, which is the one change it was written to
     * catch. The reason is that a scoped read populates no overlay at all: {@code PartitionReads} reads through
     * the index, so "neither reader's residency leaked" was true because neither reader had any.
     *
     * <p>So the assertion is made at the thing that actually differs. {@code element(id)} promotes into the
     * overlay by contract — it has been handed out and the project cannot know whether the caller mutated it —
     * so one reader touching an element must leave the other reader's overlay empty. Under the injected
     * copy-skip both views are the same object and the second assertion fails, which is what a real guard here
     * looks like.
     *
     * <p>The property is worth holding: {@code Snapshot.stateOwned()}'s own contract is that the caller only
     * reads, so handing a cache's held project straight to a reader that may promote or mutate is exactly the
     * bug the copy prevents — and the copy is the kind of thing an optimisation pass removes.
     */
    @Test
    void a_cache_hit_hands_back_an_independent_project_not_the_held_one() {
        Fixture f = declared();
        f.lazy.lazySnapshotAt(f.projectId, f.head).orElseThrow(); // warm

        BlobBackedProject a = (BlobBackedProject) f.lazy.lazySnapshotAt(f.projectId, f.head)
                .orElseThrow().stateOwned();
        BlobBackedProject b = (BlobBackedProject) f.lazy.lazySnapshotAt(f.projectId, f.head)
                .orElseThrow().stateOwned();

        assertNotSame(a, b, "two cache hits must not be the same project instance; Snapshot.state() copies "
                + "precisely so a reader cannot reach into what the cache is holding");
        assertEquals(0, a.residentElements(), "both start empty");
        assertEquals(0, b.residentElements(), "both start empty");

        a.element(id("r3-t2")); // promotes into A's overlay by contract

        assertEquals(1, a.residentElements(), "the element was promoted in the view that asked for it");
        assertEquals(0, b.residentElements(),
                "and NOT in the other reader's view. A shared project here would make one reader's promotion "
                        + "another reader's residency, which is how a per-read saving decays into a "
                        + "whole-project decode under concurrent readers -- and would let a reader mutate the "
                        + "bytes the cache goes on serving to everyone else");
    }

    /**
     * <b>A snapshot evicted between two scoped reads is reloaded and still scopes.</b> The previous entry
     * recorded that every cached test ran inside the 256 MB default against a ~4 KB blob, so the hit path was
     * covered and the eviction path was not — and the miss branch is a different piece of code: it goes back to
     * Postgres, re-indexes the BYTEA, and re-admits.
     *
     * <p>The budget is sized to hold <b>one</b> entry and not two, which is what makes this eviction rather
     * than non-admission: {@code putLazySnapshot} refuses outright anything heavier than the whole budget
     * ({@code weightBytes > budgetBytes -> return}), so a budget below one blob would exercise the
     * never-admitted path instead and never evict at all. Those are two distinct branches and the test below
     * covers the other one.
     *
     * <p>{@code evictions()} rising is the evidence the branch was actually taken; without it a budget that
     * happened to hold both entries would leave this test green as a second hit-path test.
     */
    @Test
    void a_snapshot_evicted_between_reads_is_reloaded_and_still_scopes() {
        Fixture f = declared(oneEntryBudget());

        PartitionRead before = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow();
        assertEquals(PER_RELEASE + 1, before.size(), "the control: it scopes while its snapshot is held");

        // A second version's snapshot competes for a budget that holds one, evicting the first.
        VersionId second = f.engine.commit(f.projectId, new ChangePackage(List.of(
                new AttributeOperation(id("r1-t1"), "title", null, "again")), LOG), LOG).id();
        f.lazy.lazySnapshotAt(f.projectId, second).orElseThrow();

        assertTrue(f.stats().evictions() > 0,
                "the budget must actually have evicted something, or this is just another hit-path test");

        PartitionRead after = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("after eviction the scoped read went empty: the miss branch reloads "
                        + "from Postgres and re-indexes, and it does not scope"));
        assertEquals(before.root(), after.root(), "same root through a reload");
        assertEquals(before.size(), after.size(), "and the same partition, rebuilt from the BYTEA");
        assertEquals(before.snapshotElementCount(), after.snapshotElementCount(), "and the same whole-snapshot size");
    }

    /**
     * The other branch: a budget smaller than one blob, where the snapshot is <b>never admitted</b> rather than
     * evicted. Every read is a miss, and every read must still scope — a cache that cannot help must not be
     * able to harm.
     */
    @Test
    void a_budget_too_small_to_admit_the_snapshot_still_serves_correct_scoped_reads() {
        Fixture f = declared(new CachingProviderFactory.Settings(true, 64, java.util.Set.of(), 0));

        PartitionRead read = f.engine.readPartition(f.projectId, f.head, id("r3-t2")).orElseThrow(
                () -> new AssertionError("with nothing admitted the read must fall through to the store and "
                        + "still scope"));
        assertEquals(id("release-3"), read.root());
        assertEquals(PER_RELEASE + 1, read.size());

        assertEquals(0, f.stats().entries(),
                "and nothing was admitted -- which is what distinguishes this branch from the eviction one: "
                        + "putLazySnapshot refuses anything heavier than the whole budget");
        assertEquals(0, f.stats().evictions(), "so there is nothing to evict either");
    }

    /**
     * <b>Concurrent readers of different partitions off one cached blob.</b> Named as untested by the previous
     * entry: the independence test promotes on one thread, which catches a shared instance but says nothing
     * about two readers racing. Each thread asks for a different release and must get its own.
     *
     * <p>A failure here is not a crash but a <em>mixed</em> answer — one thread's root with another's members —
     * which is why both the root and the membership are checked per thread rather than only that nothing threw.
     */
    @Test
    void concurrent_readers_each_get_their_own_partition() throws Exception {
        Fixture f = declared();
        int readers = 8;

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(readers);
        try {
            java.util.List<java.util.concurrent.Future<PartitionRead>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < readers; i++) {
                int release = i % RELEASES;
                futures.add(pool.submit(() ->
                        f.engine.readPartition(f.projectId, f.head, id("r" + release + "-t1")).orElseThrow()));
            }
            for (int i = 0; i < readers; i++) {
                PartitionRead read = futures.get(i).get(30, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(id("release-" + (i % RELEASES)), read.root(),
                        "reader " + i + " was handed another reader's partition root");
                assertEquals(PER_RELEASE + 1, read.size(), "reader " + i + " got a mixed member set");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** A budget that holds one ~4 KB snapshot and not two, measured from the blob rather than guessed. */
    private static CachingProviderFactory.Settings oneEntryBudget() {
        return new CachingProviderFactory.Settings(true, 6_000, java.util.Set.of(), 0);
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private PartitionRead PartitionReadsOf(Snapshot snapshot, Fixture f) {
        return com.humanfactor.emf.repository.partition.PartitionReads
                .of(snapshot, f.provider.declarationFingerprint(f.projectId).orElseThrow(), id("r3-t2"))
                .orElseThrow();
    }

    /**
     * {@code provider} stays typed as {@link PersistenceProvider} because that is the type the engine holds and
     * the type whose probe answer matters; {@code lazy} is the same object viewed as {@link LazySnapshotReads},
     * which is where {@code lazySnapshotAt} is declared. Keeping both is deliberate rather than tidy: the two
     * capabilities the decorator claims are separate interfaces, and the whole mechanism this class documents
     * is one of them declining on behalf of the other.
     */
    private record Fixture(String projectId, PersistenceProvider provider, LazySnapshotReads lazy,
                           VersioningEngine engine, SnapshotCache cache, VersionId head) {

        /**
         * <b>Fresh statistics, every call.</b> {@code SnapshotCache.stats()} returns an immutable record of the
         * counters as they stood, so holding one and re-reading it yields a constant — which is how the first
         * version of this class asserted a cache hit against a reading taken before the read happened, and
         * printed three identical diagnostic lines that were one record printed three times. The live thing is
         * the cache; {@code PerformanceMetrics.trackSnapshotCache(() -> cache.stats())} takes a supplier for
         * exactly this reason, and {@code Node.cacheStats()} hands out one of these frozen records too.
         */
        CacheStatsSource stats() {
            return cache.stats();
        }
    }

    /** Declared, with one commit after the declaration so the head's snapshot carries a partitioning. */
    private static Fixture declared() {
        return declared(CachingProviderFactory.Settings.defaults());
    }

    /** As above, at a chosen cache budget, so the admission and eviction branches can be reached. */
    private static Fixture declared(CachingProviderFactory.Settings settings) {
        String projectId = "pg-cached-partition-" + System.nanoTime();

        // The launcher's own assembly call, with the launcher's own defaults: this is the chain under test, and
        // building it any other way would test a deployment nobody runs.
        JdbcPersistenceProvider store = new JdbcPersistenceProvider(pool);
        CachingProviderFactory.Assembly assembly = CachingProviderFactory
                .assemble(settings, store, p -> "tenant");
        PersistenceProvider provider = assembly.provider();
        assertNotNull(assembly.cache(), "the default settings must produce a cache, or this class tests nothing");

        // Interval 1 so every version carries a snapshot: a scoped read is index-based and only a snapshot has
        // an index. The same reason the sibling fixtures give.
        VersioningEngine engine = new VersioningEngine(provider, 1);
        VersionId root = engine.share(projectId, catalogue(), LOG).id();
        provider.setDeclaration(projectId, CONTAINMENT, FRAGMENTING);
        VersionId head = engine.commit(projectId, new ChangePackage(List.of(
                new AttributeOperation(id("r0-t0"), "title", null, "touched")), LOG), LOG).id();
        return new Fixture(projectId, provider, (LazySnapshotReads) provider, engine, assembly.cache(), head);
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
