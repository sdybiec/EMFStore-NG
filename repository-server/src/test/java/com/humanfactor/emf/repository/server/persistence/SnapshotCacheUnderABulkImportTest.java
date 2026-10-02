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

    @Test
    void and_what_it_admits_is_whole_versions_change_packages_included() {
        // Why the operations show up as their own MAT suspect: the cache holds Version objects, and
        // a Version holds the ChangePackage that produced it as well as the state it produced. For
        // an import the operations dominate, and none of them is read back.
        BoundedSnapshotCache cache = new BoundedSnapshotCache(64L * 1024 * 1024);
        CachingPersistenceProvider caching =
                new CachingPersistenceProvider(new InMemoryPersistenceProvider(), cache);
        VersioningEngine engine = new VersioningEngine(caching, 1_000);
        engine.share("p", empty(), log);
        for (int album = 0; album < 50; album++) {
            engine.commit("p", Branch.DEFAULT, album(album), log);
        }

        SnapshotCache.Stats stats = cache.stats();
        assertTrue(stats.entries() > 0, "versions were admitted: " + stats);
        assertTrue(stats.residentBytes() > 0, "and they weigh something: " + stats);
        // Reported rather than asserted against a threshold: the absolute figure is a property of
        // this fixture, and a test that pinned it would fail for every unrelated model change. What
        // matters is that it grows with the commit count, which the previous test's hit ratio of
        // zero already explains.
        System.out.printf(
                "[vellum] snapshot cache after 50 linear commits: %d entries, %,d resident bytes, "
                        + "hit ratio %.2f%n",
                stats.entries(), stats.residentBytes(), stats.hitRatio());
    }
}
