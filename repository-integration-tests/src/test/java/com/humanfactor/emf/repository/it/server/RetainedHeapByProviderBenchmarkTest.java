package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.server.VersioningEngine;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.lang.ref.Reference;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Retained heap by provider</b> (spec §12, §14): how server memory scales with history depends entirely on
 * the {@link PersistenceProvider}. {@link InMemoryPersistenceProvider} keeps every version — snapshots being
 * full live {@code Project} object graphs — resident forever, so its retained heap grows with the history.
 * {@link JdbcPersistenceProvider} spills each version to the datastore as encoded bytes and decodes on demand,
 * so its retained heap stays ~flat regardless of history (the model lives on disk, not the Java heap).
 *
 * <p>This sweeps the version count and measures, per provider, the retained heap (a post-GC
 * {@code Runtime} used-heap delta while the provider is held live), alongside the logical data size (Σ encoded
 * bytes) for context. The result: the in-memory provider's heap tracks the data size and climbs; the JDBC
 * provider's heap stays low and flat while the same data grows on disk — the reason production runs on JDBC.
 *
 * <p>Heap measurement is intrinsically noisy, so the numbers are read as a <b>scaling law</b>, not exact
 * bytes; only the structural facts are asserted (in-memory heap grows with history; JDBC heap stays far below
 * it). The JDBC arm uses <b>file-based</b> H2 with a small page cache so the bytes land on disk, not in heap.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=RetainedHeapByProviderBenchmarkTest -Dvellum.bench=true -DargLine=-Xmx1g}.
 * Tunables: {@code -Dvellum.bench.depths} (100,300,600,1000), {@code -Dvellum.bench.snapshotInterval} (5).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class RetainedHeapByProviderBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 1_000);
    private final int interval = Integer.getInteger("vellum.bench.snapshotInterval", 5);
    private final String depthsCsv = System.getProperty("vellum.bench.depths", "100,300,600,1000");

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "heap");
    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Test
    void benchmarkRetainedHeapByProvider(@TempDir Path work) throws Exception {
        int[] depths = parse(depthsCsv);
        GutenbergFixture fx = GutenbergFixture.small(smallBooks);
        ModelElementId book = fx.bookIds().get(0);

        // Warm up both build paths so class-loading/JIT don't land in the first measured baseline.
        touch(buildInMemory(fx, book, 20));
        touch(buildJdbc(fx, book, 20, h2FileUrl(work, "warmup")));

        System.out.printf("%n==== retained heap by provider: %s — %,d elements, snapshot interval %d ====%n",
                fx.label(), fx.elementCount(), interval);
        System.out.printf("  %-10s %-13s %-16s %-16s %-10s%n",
                "versions", "logical data", "in-memory heap", "jdbc heap", "in-mem/jdbc");

        long[] inMemHeap = new long[depths.length];
        long[] jdbcHeap = new long[depths.length];
        for (int i = 0; i < depths.length; i++) {
            int d = depths[i];

            long base = usedHeapAfterGc();
            InMemoryPersistenceProvider inMem = buildInMemory(fx, book, d);
            inMemHeap[i] = usedHeapAfterGc() - base;
            long logicalData = sumEncoded(inMem); // uses inMem → keeps it live across the measurement
            Reference.reachabilityFence(inMem);

            base = usedHeapAfterGc();
            JdbcPersistenceProvider jdbc = buildJdbc(fx, book, d, h2FileUrl(work, "db" + d));
            jdbcHeap[i] = usedHeapAfterGc() - base;
            assertEquals(inMem.versionCount("h"), jdbc.versionCount("h"), "both providers store the same history");
            Reference.reachabilityFence(jdbc);

            System.out.printf("  %-10d %-13s %-16s %-16s %-10s%n", d, humanBytes(logicalData),
                    humanBytes(inMemHeap[i]), humanBytes(jdbcHeap[i]),
                    String.format("%.1fx", inMemHeap[i] / (double) Math.max(1, jdbcHeap[i])));
        }

        // The structural facts (heap magnitudes are noisy; these gaps are large): in-memory heap grows with
        // history, and the JDBC provider's heap stays far below it because the model lives on disk.
        int last = depths.length - 1;
        assertTrue(inMemHeap[last] > inMemHeap[0] * 1.5,
                "in-memory retained heap must grow with history: " + inMemHeap[0] + " → " + inMemHeap[last]);
        assertTrue(jdbcHeap[last] < inMemHeap[last],
                "JDBC retained heap must stay below the in-memory provider's at the deepest history");
    }

    // ---- builders -------------------------------------------------------------

    private InMemoryPersistenceProvider buildInMemory(GutenbergFixture fx, ModelElementId book, int depth) {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        grow(new VersioningEngine(store, interval), fx, book, depth);
        return store;
    }

    private JdbcPersistenceProvider buildJdbc(GutenbergFixture fx, ModelElementId book, int depth, String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        JdbcPersistenceProvider store = new JdbcPersistenceProvider(ds);
        grow(new VersioningEngine(store, interval), fx, book, depth);
        return store;
    }

    private void grow(VersioningEngine engine, GutenbergFixture fx, ModelElementId book, int depth) {
        engine.share("h", fx.copy(), log);
        for (int v = 0; v < depth; v++) {
            engine.commit("h", Branch.DEFAULT,
                    new ChangePackage(List.of(new AttributeOperation(book, "title", null, "t" + v)), log), log);
        }
    }

    // ---- measurement ----------------------------------------------------------

    private long sumEncoded(PersistenceProvider store) {
        long total = 0;
        for (Version v : store.versions("h")) {
            total += codec.encode("h", v).length;
        }
        return total;
    }

    private static long usedHeapAfterGc() {
        Runtime rt = Runtime.getRuntime();
        for (int i = 0; i < 4; i++) {
            rt.gc();
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return rt.totalMemory() - rt.freeMemory();
    }

    // ---- helpers --------------------------------------------------------------

    // File-based H2 with a small cache: the encoded versions land on disk, so JDBC retained heap is the
    // provider plus a bounded page cache — not the history.
    private static String h2FileUrl(Path dir, String name) {
        return "jdbc:h2:file:" + dir.resolve(name).toAbsolutePath() + ";DB_CLOSE_DELAY=-1;CACHE_SIZE=4096";
    }

    private static void touch(PersistenceProvider store) {
        assertTrue(store.versionCount("h") > 0);
    }

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1f KB", bytes / 1024.0);
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] depths = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            depths[i] = Integer.parseInt(parts[i].trim());
        }
        java.util.Arrays.sort(depths);
        return depths;
    }
}
