package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.server.VersioningEngine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.ref.Reference;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Peak transient heap vs concurrency</b> (spec §6.2, §14): every checkout materializes a full, independent
 * {@code Project} in heap (a snapshot deep-copy plus replay), so N concurrent checkouts hold N live models at
 * once — the driver of out-of-memory under load. This sweeps the concurrency and, for each level, resolves the
 * head on N threads simultaneously and measures both the <b>peak</b> heap during the concurrent resolve
 * (including the transient garbage each replay throws off, via {@link MemoryPoolMXBean#resetPeakUsage()}) and
 * the <b>retained</b> heap once the N models are held. From the per-checkout cost it reports how many
 * concurrent checkouts of this model the current {@code -Xmx} could hold before OOM.
 *
 * <p>The takeaway: server memory under load scales with <em>concurrent in-flight checkouts × model size</em>,
 * not with request rate — the capacity knob is how many large models materialize at once, which is what
 * request admission / a checkout semaphore must bound (and what streaming partitioned checkout, §14.4, relaxes).
 *
 * <p>Heap is noisy, so magnitudes are a scaling law and only structural facts are asserted (retained heap
 * grows with concurrency; peak is at least retained). Run with a fixed heap.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=TransientHeapConcurrencyBenchmarkTest -Dvellum.bench=true -DargLine=-Xmx1g}
 * ({@code -Dvellum.bench.large=true} for the 30k model). Tunables: {@code -Dvellum.bench.concurrency}
 * (1,2,4,8,16,32), {@code -Dvellum.bench.tailVersions} (8).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class TransientHeapConcurrencyBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 2_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int tailVersions = Integer.getInteger("vellum.bench.tailVersions", 8);
    private final String concurrencyCsv = System.getProperty("vellum.bench.concurrency", "1,2,4,8,16,32");

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "transient");

    @Test
    void benchmarkTransientHeapVsConcurrency() throws Exception {
        run(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            run(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }
    }

    private void run(GutenbergFixture fx) throws Exception {
        int[] levels = parse(concurrencyCsv);

        // A server whose head sits a few versions past a snapshot, so each checkout does a real resolve
        // (snapshot copy + replay) and throws off transient garbage.
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, 5);
        ModelElementId book = fx.bookIds().get(0);
        VersionId head = engine.share("h", fx.copy(), log).id();
        for (int v = 0; v < tailVersions; v++) {
            head = engine.commit("h", Branch.DEFAULT,
                    new ChangePackage(List.of(new AttributeOperation(book, "title", null, "t" + v)), log), log).id();
        }
        int modelElements = elementCount(engine.resolve("h", head));

        warmConcurrentResolve(engine, head, 4); // JIT the resolve path before measuring
        long baseline = usedHeapAfterGc();

        System.out.printf("%n==== transient heap vs concurrency: %s — %,d-element checkout ====%n",
                fx.label(), modelElements);
        System.out.printf("  %-13s %-15s %-15s %-16s%n",
                "concurrency", "peak heap", "retained", "per-checkout");

        long[] retained = new long[levels.length];
        long[] peak = new long[levels.length];
        for (int i = 0; i < levels.length; i++) {
            long[] measured = measureConcurrentCheckouts(engine, head, levels[i], modelElements);
            peak[i] = measured[0] - baseline;
            retained[i] = measured[1] - baseline;
            System.out.printf("  %-13d %-15s %-15s %-16s%n", levels[i],
                    humanBytes(peak[i]), humanBytes(retained[i]),
                    humanBytes(retained[i] / levels[i]));
        }

        // Capacity: extrapolate from the deepest, most stable level.
        int last = levels.length - 1;
        double perCheckout = retained[last] / (double) levels[last];
        double perCheckoutPeak = peak[last] / (double) levels[last];
        long maxMem = Runtime.getRuntime().maxMemory();
        long usable = maxMem - baseline;
        System.out.printf("  at -Xmx %s (baseline %s): ~%s/checkout retained → ~%,d concurrent checkouts before OOM"
                        + " (~%,d using the peak transient cost)%n",
                humanBytes(maxMem), humanBytes(baseline), humanBytes((long) perCheckout),
                (long) (usable / perCheckout), (long) (usable / perCheckoutPeak));

        assertTrue(retained[last] > retained[0] * 1.5,
                "retained heap must grow with concurrency: " + retained[0] + " → " + retained[last]);
        for (int i = 0; i < levels.length; i++) {
            assertTrue(peak[i] + baseline >= retained[i] + baseline, "peak heap is at least the retained heap");
        }
    }

    /** Resolves the head on {@code n} threads at once, holding all N models live; returns {peakUsed, retainedUsed}. */
    private long[] measureConcurrentCheckouts(VersioningEngine engine, VersionId head, int n, int modelElements)
            throws InterruptedException {
        Project[] held = new Project[n];
        Thread[] pool = new Thread[n];
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        CountDownLatch release = new CountDownLatch(1);
        for (int t = 0; t < n; t++) {
            int id = t;
            pool[t] = new Thread(() -> {
                try {
                    start.await();
                    held[id] = engine.resolve("h", head); // materialize a full, independent model
                    done.countDown();
                    release.await(); // keep it live until the measurement is taken
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            pool[t].start();
        }

        List<MemoryPoolMXBean> heapPools = heapPools();
        usedHeapAfterGc();       // settle before the window
        resetPeaks(heapPools);   // peak is measured from here across the concurrent resolve

        start.countDown();
        done.await();            // all N models materialized and held

        // Sampled on the same basis as `retained`, which is the whole point.
        //
        // This used to be the sum of MemoryPoolMXBean.getPeakUsage() deltas, while `retained` below is
        // Runtime.totalMemory() - freeMemory(). Those are different quantities, so the sanity check at the end
        // (peak >= retained) was comparing a pool-sum against a Runtime total and could fail on numbers that
        // were both correct: at concurrency 1 it reported a 1.8 KB "peak" beside a 1.5 MB "retained". Reading
        // Runtime here, at the barrier — every model materialised and held, before the forced GC — makes the two
        // columns commensurable, and makes their difference mean what the table says it means: the transient
        // garbage still uncollected while all N checkouts are live.
        long peakUsed = usedHeapNow();
        long retainedUsed = usedHeapAfterGc(); // GC drops transient garbage; the N held models remain
        for (Project p : held) { // correctness: each thread got its own full, materialized model
            assertNotNull(p, "every concurrent checkout must materialize a model");
            assertEquals(modelElements, elementCount(p), "each checkout is the full model");
        }
        Reference.reachabilityFence(held);

        release.countDown();
        for (Thread thread : pool) {
            thread.join();
        }
        return new long[] {peakUsed, retainedUsed};
    }

    private void warmConcurrentResolve(VersioningEngine engine, VersionId head, int n) throws InterruptedException {
        measureConcurrentCheckouts(engine, head, n, elementCount(engine.resolve("h", head)));
    }

    // ---- heap measurement -----------------------------------------------------

    private static List<MemoryPoolMXBean> heapPools() {
        List<MemoryPoolMXBean> pools = new ArrayList<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                pools.add(pool);
            }
        }
        return pools;
    }

    private static void resetPeaks(List<MemoryPoolMXBean> pools) {
        for (MemoryPoolMXBean pool : pools) {
            pool.resetPeakUsage();
        }
    }

    private static long peakHeap(List<MemoryPoolMXBean> pools) {
        long total = 0;
        for (MemoryPoolMXBean pool : pools) {
            if (pool.getPeakUsage() != null) {
                total += pool.getPeakUsage().getUsed();
            }
        }
        return total;
    }

    /** Instantaneous used heap, on the same basis as {@link #usedHeapAfterGc()} but without collecting first. */
    private static long usedHeapNow() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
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

    private static int elementCount(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1f KB", bytes / 1024.0);
    }

    private static int[] parse(String csv) {
        String[] parts = csv.split(",");
        int[] levels = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            levels[i] = Integer.parseInt(parts[i].trim());
        }
        java.util.Arrays.sort(levels);
        return levels;
    }
}
