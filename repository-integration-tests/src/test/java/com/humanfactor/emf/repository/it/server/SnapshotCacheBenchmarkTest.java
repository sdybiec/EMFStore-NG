package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.BoundedSnapshotCache;
import com.humanfactor.emf.repository.server.persistence.CachingPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.SnapshotCache;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.server.VersioningEngine;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Snapshot cache</b> (spec §12, §14) — the payoff of the {@link CachingPersistenceProvider} "missing
 * middle" over a byte-backed store. A JDBC provider re-reads and re-decodes every version on every
 * {@code resolve}; the cache serves decoded versions from memory. Two parts:
 *
 * <ul>
 *   <li><b>hot-head resolve</b> — resolving a branch head repeatedly (the common checkout pattern): raw JDBC
 *       (decode every time) vs cached (decode once), reporting the speedup and the hit ratio.</li>
 *   <li><b>budget → hit ratio</b> — a fixed working set of distinct versions resolved round-robin while the
 *       cache byte budget is swept: the hit ratio climbs and resolve time falls as the budget grows to hold
 *       the working set, the curve that sizes the cache (spec §13.3.1).</li>
 * </ul>
 *
 * Correctness/structure is asserted (cache beats raw on repeat resolve; hit ratio rises with budget); the
 * magnitudes are read as a scaling law. H2 in-memory still decodes on every read, so it exercises the decode
 * cost the cache removes.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=SnapshotCacheBenchmarkTest -Dvellum.bench=true} ({@code -Dvellum.bench.large=true}
 * adds the real dataset). Tunables: {@code -Dvellum.bench.versions} (400), {@code -Dvellum.bench.snapshotInterval} (25).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class SnapshotCacheBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 1_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versions = Integer.getInteger("vellum.bench.versions", 400);
    private final int interval = Integer.getInteger("vellum.bench.snapshotInterval", 25);

    private static int dbSeq = 0;
    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "cache");

    @Test
    void benchmarkSnapshotCache() throws Exception {
        run(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            run(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }
    }

    private void run(GutenbergFixture fx) {
        boolean large = fx.dataset() == GutenbergFixture.Dataset.REAL_LARGE;
        int nVersions = large ? Math.min(120, versions) : versions;

        // Build the history once on H2 (each version() read decodes from the DB — the cost the cache removes).
        JdbcDataSource ds = newDb();
        VersionId head = build(ds, fx, nVersions);
        System.out.printf("%n==== snapshot cache: %s — %,d elements, %,d versions, interval %d ====%n",
                fx.label(), fx.elementCount(), nVersions, interval);

        // ---- Part A: hot-head resolve — raw JDBC vs cached ----
        int iters = large ? 20 : 60;
        VersioningEngine raw = new VersioningEngine(new JdbcPersistenceProvider(ds), interval);
        double rawMs = timeResolves(raw, List.of(head), iters);

        SnapshotCache cache = new BoundedSnapshotCache(256L * 1024 * 1024);
        CachingPersistenceProvider cachingProvider = new CachingPersistenceProvider(new JdbcPersistenceProvider(ds), cache);
        VersioningEngine cached = new VersioningEngine(cachingProvider, interval);
        double cachedMs = timeResolves(cached, List.of(head), iters);
        SnapshotCache.Stats a = cache.stats();

        System.out.printf("  hot-head resolve (×%d):%n", iters);
        System.out.printf("    raw JDBC    %8.3f ms%n", rawMs);
        System.out.printf("    cached      %8.3f ms   (%.1f× faster; hit ratio %.2f, %s resident)%n",
                cachedMs, rawMs / cachedMs, a.hitRatio(), humanBytes(a.residentBytes()));

        // ---- Part B: budget → hit ratio, over a fixed working set of distinct versions ----
        List<VersionId> workingSet = evenlySpaced(ds, nVersions, large ? 8 : 20);
        long[] budgets = {256 * 1024, 1024 * 1024, 4L * 1024 * 1024, 16L * 1024 * 1024, 64L * 1024 * 1024};
        System.out.printf("  budget → hit ratio (%d distinct versions, round-robin):%n", workingSet.size());
        System.out.printf("    %-10s %-11s %-11s %-12s%n", "budget", "resident", "hit ratio", "resolve mean");
        double firstHit = -1;
        double lastHit = -1;
        for (long budget : budgets) {
            SnapshotCache c = new BoundedSnapshotCache(budget);
            VersioningEngine e = new VersioningEngine(new CachingPersistenceProvider(new JdbcPersistenceProvider(ds), c), interval);
            double ms = timeResolves(e, workingSet, 6);
            SnapshotCache.Stats s = c.stats();
            System.out.printf("    %-10s %-11s %-11.2f %-12s%n", humanBytes(budget),
                    humanBytes(s.residentBytes()), s.hitRatio(), String.format("%.3f ms", ms));
            if (firstHit < 0) {
                firstHit = s.hitRatio();
            }
            lastHit = s.hitRatio();
        }

        // Order matters here, and the reason is a finding. A wall-clock comparison of two sequential runs measures
        // JIT and JDBC warm-up as much as it measures caching: with BoundedSnapshotCache patched to admit nothing,
        // this benchmark still printed "1.3x faster" and the timing line below still PASSED. Only the hit ratio
        // caught it. The clock is kept — a cache that becomes slower is worth catching — but it is asserted last,
        // so the claim it looks like it is making ("the cache works") is carried by the ratios, not by the clock.
        assertTrue(a.hitRatio() > 0.8, "resolving one head repeatedly should be almost all hits");
        assertTrue(lastHit > firstHit, "hit ratio must rise as the budget grows to fit the working set");
        assertTrue(cachedMs < rawMs, "the cache must make a repeat resolve faster than raw JDBC");
    }

    // ---- helpers --------------------------------------------------------------

    private VersionId build(JdbcDataSource ds, GutenbergFixture fx, int nVersions) {
        VersioningEngine engine = new VersioningEngine(new JdbcPersistenceProvider(ds), interval);
        ModelElementId book = fx.bookIds().get(0);
        engine.share("h", fx.copy(), log);
        VersionId head = engine.requireBranch("h", Branch.DEFAULT).head();
        for (int v = 0; v < nVersions; v++) {
            head = engine.commit("h", Branch.DEFAULT,
                    new ChangePackage(List.of(new AttributeOperation(book, "title", null, "t" + v)), log), log).id();
        }
        return head;
    }

    /** Mean per-resolve time (ms) over {@code iters} passes of {@code targets}, after a warmup pass. */
    private double timeResolves(VersioningEngine engine, List<VersionId> targets, int iters) {
        for (VersionId id : targets) {
            engine.resolve("h", id); // warmup (and, for the cached arm, cold-fill)
        }
        long t0 = System.nanoTime();
        for (int i = 0; i < iters; i++) {
            for (VersionId id : targets) {
                engine.resolve("h", id);
            }
        }
        return (System.nanoTime() - t0) / 1e6 / (iters * (double) targets.size());
    }

    private List<VersionId> evenlySpaced(JdbcDataSource ds, int nVersions, int count) {
        List<VersionId> all = new ArrayList<>();
        JdbcPersistenceProvider store = new JdbcPersistenceProvider(ds);
        for (Version v : store.versions("h")) {
            all.add(v.id());
        }
        all.sort((x, y) -> x.value().compareTo(y.value()));
        List<VersionId> picked = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            picked.add(all.get((int) Math.round((double) i * (all.size() - 1) / (count - 1))));
        }
        return picked;
    }

    private static JdbcDataSource newDb() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cache-" + (++dbSeq) + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.0f KB", bytes / 1024.0);
    }
}
