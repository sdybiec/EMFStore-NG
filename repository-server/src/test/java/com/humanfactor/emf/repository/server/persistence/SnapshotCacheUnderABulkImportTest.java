package com.humanfactor.emf.repository.server.persistence;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the snapshot cache does for a workload that only ever commits: nothing, expensively.
 *
 * <p><b>Measured from a reported client failure.</b> A 44,400-file import into an embedded Vellum
 * died of {@code OutOfMemoryError} in a 2 GB heap, and MAT on the dump named this tier as the
 * largest retainer: one {@code RepositoryService} holding 495 MB, 378 MB of it accumulated in the
 * {@code LinkedHashMap} inside {@link BoundedSnapshotCache}, plus 140,301
 * {@link CreateDeleteOperation} retaining a further 173 MB — 45% of the live heap between them.
 *
 * <p>The cache is not broken. It is a correct size-weighted LRU and it is doing what it was told.
 * The problem is the workload: a bulk import is a <em>linear chain of commits</em>, and
 * {@code RepositoryService.commit} resolves the base version each time. Version <i>k</i> is read
 * exactly once, by commit <i>k+1</i>, and never again — so every fetch is a miss, every miss is
 * admitted, and the cache fills with versions that will not be read. **A hit ratio of zero is not a
 * sizing problem; it is the cache paying rent on a working set of one.**
 *
 * <p><b>Half of that is gone as of D-207, and this class is where the difference shows.</b> The
 * engine's commit path no longer reads a version at all — it reads a
 * {@link com.humanfactor.emf.repository.version.VersionHeader}, which the caching decorator answers
 * without admitting anything. So the second test below now asserts that <em>nothing</em> is admitted,
 * where it used to assert the opposite and was right to. The hit ratio of zero in the first test is
 * unchanged and still means what it meant: the lookups that remain are header lookups, and they are
 * misses that cost a scalar {@code SELECT} rather than a project.
 *
 * <p>Two things make the cost worse than the budget suggests, and this test pins both:
 *
 * <ul>
 *   <li>A cached {@link com.humanfactor.emf.repository.version.Version} carries its
 *       {@code ChangePackage} <em>as well as</em> its {@code Snapshot}. For an import whose commits
 *       are 40,000 operations each, the operations are the larger half — which is exactly why MAT
 *       found the {@code CreateDeleteOperation}s and the cache map as two suspects sharing one
 *       reference chain.
 *   <li>The budget is denominated in <b>serialized</b> bytes ({@code weightCodec.encode(…).length}),
 *       while what is retained is the decoded object graph. The reported dump is the measurement:
 *       a 256 MB default budget against 378 MB of retained heap, about 1.5x, and the factor is a
 *       property of the metamodel rather than a constant.
 * </ul>
 */
class SnapshotCacheUnderABulkImportTest {

    private final LogMessage log = new LogMessage("importer", Instant.EPOCH, "import");

    /** One "album": a handful of elements created together, the shape a cohort commit has. */
    private ChangePackage album(int n) {
        List<com.humanfactor.emf.repository.operation.AbstractOperation> ops = new ArrayList<>();
        for (int track = 0; track < 10; track++) {
            ModelElementId id = ModelElementId.fromString("a" + n + "t" + track);
            ModelElement element = ModelElement.create(id, "Track");
            element.setAttribute("title", "Track " + track + " of album " + n);
            ops.add(new CreateDeleteOperation(element, false));
            ops.add(new AttributeOperation(id, "position", null, String.valueOf(track)));
        }
        return new ChangePackage(ops, log);
    }

    private InMemoryProject empty() {
        return new InMemoryProject();
    }

    @Test
    void a_linear_chain_of_commits_never_hits_the_cache_once() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
        CachingPersistenceProvider caching =
                new CachingPersistenceProvider(new InMemoryPersistenceProvider(), cache);
        VersioningEngine engine = new VersioningEngine(caching, 1_000);
        engine.share("p", empty(), log);

        for (int album = 0; album < 200; album++) {
            engine.commit("p", Branch.DEFAULT, album(album), log);
        }

        SnapshotCache.Stats stats = cache.stats();
        // The number this test exists for. Anything above zero would mean some version is read
        // twice and the cache is earning its budget; zero means it is not.
        assertEquals(0.0, stats.hitRatio(), 1e-9,
                "a bulk import reads each version at most once, so the cache cannot hit: "
                        + stats);
        assertTrue(stats.misses() > 0, "the commits did resolve through the cache: " + stats);
    }

    /**
     * And it now admits <b>nothing at all</b>, which is what D-207 changed about this workload.
     *
     * <p>This test used to assert the opposite, and that was right when it was written: the commit path read
     * the base version through this cache, so every commit admitted a whole {@code Version} — snapshot,
     * change package and all — that nothing would ever read back. The figures in this class's comment are
     * what that cost looked like in a 2 GB heap.
     *
     * <p>{@code VersioningEngine.commit} no longer reads a version. It asks for a
     * {@link com.humanfactor.emf.repository.version.VersionHeader}, and
     * {@code CachingPersistenceProvider.headerOf} answers a hit from the cache and <b>admits nothing on a
     * miss</b> — for the reason {@code branchOf} already gave: a caller that wants six scalars is not evidence
     * that the whole version will be wanted. So the misses stay (something does ask) and the entries go to
     * zero, which is the cache no longer paying rent on a working set of one.
     *
     * <p>The assertion is inverted rather than deleted, deliberately. A deleted test would leave nothing
     * saying that a bulk import must not fill this cache, and the way that would come back is a future caller
     * reaching for {@code version()} on the commit path again — which is precisely what happened between
     * D-230 and D-207.
     */
    @Test
    void and_it_admits_nothing_at_all_because_the_commit_path_reads_no_version() {
        BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
        CachingPersistenceProvider caching =
                new CachingPersistenceProvider(new InMemoryPersistenceProvider(), cache);
        VersioningEngine engine = new VersioningEngine(caching, 1_000);
        engine.share("p", empty(), log);
        for (int album = 0; album < 50; album++) {
            engine.commit("p", Branch.DEFAULT, album(album), log);
        }

        SnapshotCache.Stats stats = cache.stats();
        assertEquals(0, stats.entries(),
                "a bulk import must admit no version into this cache (D-207): " + stats);
        assertEquals(0L, stats.residentBytes(),
                "and so it must weigh nothing: " + stats);
        assertTrue(stats.misses() > 0,
                "something still asks the cache — the header lookups do, and admit nothing: " + stats);
        System.out.printf(
                "[vellum] snapshot cache after 50 linear commits: %d entries, %,d resident bytes, "
                        + "hit ratio %.2f%n",
                stats.entries(), stats.residentBytes(), stats.hitRatio());
    }
}
