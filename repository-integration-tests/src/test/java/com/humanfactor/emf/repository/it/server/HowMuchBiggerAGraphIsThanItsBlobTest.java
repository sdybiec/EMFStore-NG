package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.BlobBackedProject;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.lang.ref.Reference;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>How much bigger a decoded graph is than the blob it came from</b> — the ratio ADR 0017 §5.2 states as
 * "about 4x" and this repository had never measured.
 *
 * <h2>Why the number matters, and where it came from</h2>
 *
 * <p>{@code BoundedSnapshotCache} holds versions in two representations under one byte budget, and weighs both
 * at the blob's length: a {@code lazySnapshotAt} entry at the length of the array it holds, a {@code version()}
 * entry at {@code VersionCodec.sizeOf}, which is that same length to the byte — while retaining the <b>decoded
 * graph</b>. So the gauge an operator sizes a heap with is out by this ratio for every decoded entry, and
 * {@code docs/snapshot-cache.md} could only say "a lower bound" while nobody had measured it. (It also said the
 * lazy half was <em>exact</em>. The table below is why that was two claims too strong rather than one.)
 *
 * <p>The "about 4x" in ADR 0017 is not invented, but it is also not a measurement of this code: it is arithmetic
 * over the embedder's heap dump at 503,497 elements — <b>1,476 bytes per element resident against 372 bytes per
 * element encoded</b> (§6). That is one model, on one metamodel, through the client-side mapper rather than
 * through {@code BinaryVersionCodec.decode}. This test measures the ratio the cache actually pays, on this
 * repository's codec and fixtures, and reports a per-element column so the two can be compared rather than
 * conflated.
 *
 * <h2>What is measured</h2>
 *
 * <ul>
 *   <li><b>blob</b> — {@code codec.encode(...).length}, and {@code codec.sizeOf} asserted equal to it. Exact.
 *       This is the number the cache stores as the entry's weight, in <em>both</em> halves.</li>
 *   <li><b>graph</b> — the retained heap of {@code copies} independently decoded {@code Version}s, divided by
 *       {@code copies}: a post-GC {@code Runtime} used-heap delta while the list is held live, the idiom
 *       {@code RetainedHeapByProviderBenchmarkTest} uses. The blob itself is live on both sides of the baseline,
 *       so it is not in the delta.</li>
 *   <li><b>lazy</b> — the same, for {@code copies} blob-backed snapshots, each over its <em>own</em> copy of the
 *       bytes. That is what one cache entry retains: the array plus the offset index built over it. Measuring it
 *       alongside the graph is what turns the ratio into the gauge's two error terms rather than one.</li>
 * </ul>
 *
 * <p><b>Heap figures are noisy and the blob is not</b>, so the ratio is read as a scaling law and the assertions
 * are shapes: that the two weights the cache stores are the same number, that each arm produced the
 * implementation it is named after, that a graph is larger than its blob, and that a lazy entry retains less than
 * an eager one. No threshold is asserted on a ratio, because a threshold on one machine's heap sample is a number
 * pretending to be a claim.
 *
 * <h2>What it measured: the ratio is 7.9-10.7x, and the 4x does not transfer</h2>
 *
 * <p>Three runs on this project's build machine, 8 copies per arm. The blob column is exact and identical
 * across runs; the heap columns are given as the range the three produced.
 *
 * <pre>
 *   model                        blob (exact)    graph/blob   lazy/blob   B/element: blob / graph
 *   synthetic-small,    231 el        34.4 KB   10.60-10.74x  1.06-1.12x      152 / 1,614-1,636
 *   synthetic-small,  1,151 el       174.9 KB   10.42-10.46x  1.09-1.11x      155 / 1,621-1,628
 *   synthetic-small,  5,751 el       914.2 KB    9.85- 9.86x  1.10x           162 / 1,603-1,605
 *   real-large,      30,292 el         4.8 MB    7.89- 7.90x  1.36x           164 / 1,301-1,302
 * </pre>
 *
 * <p><b>A decoded cache entry retains 8-11 times the weight the cache recorded for it</b>, not four times. On
 * a 256 MB budget that is the difference between a cache that fits in a 512 MB heap and one that needs 2 GB,
 * so it is not a rounding correction to ADR 0017's figure.
 *
 * <p><b>But the 4x is not a mistake either, and where it came apart is the useful part.</b> Split the ratio
 * into its two per-element halves and only one of them disagrees with the heap dump:
 *
 * <ul>
 *   <li><b>Resident bytes per element agree</b> — 1,301-1,636 here against the dump's 1,476, across two
 *       metamodels and a 130x range of model size. A decoded element costs about 1.5 KB and that number
 *       travels.</li>
 *   <li><b>Encoded bytes per element do not</b> — 152-164 here against the dump's 372, a factor of 2.3. The
 *       blob is what the model's elements <em>contain</em>: Gutenberg books carry short titles and a category
 *       enum, where the embedder's elements carry file paths, hashes and timestamps.</li>
 * </ul>
 *
 * <p>So "about 4x" is a property of one model's data, not of this codec, and a sizing guide that quotes it as
 * the cache's error is quoting the wrong model's. What transfers is the resident per-element figure; the ratio
 * has to be divided by whatever the deployment's own blob costs per element, which a running server can read
 * off {@code resident_bytes / entries}.
 *
 * <h2>The lazy half is not exact either, and ADR 0017 predicted by how much</h2>
 *
 * <p>{@code docs/snapshot-cache.md} called {@code residentBytes} "exact for the lazy half" because a blob entry
 * is weighed at the length of the array it holds. It retains <b>1.06-1.36x</b> that: the array plus the offset
 * index built over it. ADR 0017 §6's arithmetic put the index at roughly 21 MB over a 195 MB blob, which is
 * <b>1.11x</b> — and the synthetic rows measure 1.09-1.12. So the gauge is a lower bound on <em>both</em>
 * halves; it is just that one of them is out by a tenth and the other by an order of magnitude.
 *
 * <h2>Two things deliberately not asserted</h2>
 *
 * <p><b>No floor on the lazy column, although an exact one exists.</b> Each copy clones the blob, so a lazy
 * entry cannot retain less than 1.00x its weight — and a run of this test at 231 elements reported
 * <b>0.80x</b>. Nothing was wrong with the code: 8 copies of a 34 KB array is 275 KB, and a post-GC
 * {@code Runtime} sample does not resolve it. That measurement is the clearest available statement of this
 * method's precision, so it is recorded here instead of being turned into a guard that would fail on the
 * smallest model for reasons that have nothing to do with the cache.
 *
 * <p><b>No claim that the ratio falls with model size.</b> It reads that way — 10.7x, 10.4x, 9.9x, 7.9x down
 * the table — but the last row changes metamodel as well as size ({@code library220.ecore}, a feature map and an
 * enum, against generated {@code library.ecore}), so the step from 9.9 to 7.9 is not a continuation of the three
 * above it. Within the one metamodel the decline over a 25x size range is 10.7x to 9.9x, which is small enough
 * to be this machine.
 *
 * <p>Opt-in: {@code mvn -q -pl repository-integration-tests test -Dtest=HowMuchBiggerAGraphIsThanItsBlobTest
 * -Dvellum.bench=true} ({@code -Dvellum.bench.large=true} adds the real dataset — it holds {@code copies} whole
 * graphs at once, so give it heap). Tunables: {@code -Dvellum.bench.copies} (8).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class HowMuchBiggerAGraphIsThanItsBlobTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "graph vs blob");

    private final int copies = Integer.getInteger("vellum.bench.copies", 8);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Test
    void howMuchBiggerADecodedGraphIsThanTheBlobItCameFrom() throws Exception {
        List<GutenbergFixture> models = new ArrayList<>();
        models.add(GutenbergFixture.small(200));
        models.add(GutenbergFixture.small(1_000));
        models.add(GutenbergFixture.small(5_000));
        if (includeLarge) {
            models.add(GutenbergFixture.real());
        }

        // Class-loading and JIT for both read paths, before the first baseline is taken.
        warmUp(models.get(0));

        System.out.printf("%n==== how much bigger a decoded graph is than its blob ====%n");
        System.out.printf("     %d independent copies per arm, retained heap post-GC%n%n", copies);
        System.out.printf("  %-28s %12s %12s %12s %8s %8s  %s%n",
                "model", "blob", "graph", "lazy", "graph/", "lazy/", "B/element");
        System.out.printf("  %-28s %12s %12s %12s %8s %8s  %s%n",
                "", "(exact)", "(heap)", "(heap)", "blob", "blob", "blob / graph");

        List<Row> rows = new ArrayList<>();
        for (GutenbergFixture fx : models) {
            Row row = measure(fx);
            rows.add(row);
            System.out.printf("  %-28s %12s %12s %12s %7.2fx %7.2fx  %,d / %,d%n",
                    row.model, humanBytes(row.blobBytes), humanBytes(row.graphBytes), humanBytes(row.lazyBytes),
                    row.graphBytes / (double) row.blobBytes, row.lazyBytes / (double) row.blobBytes,
                    row.blobBytes / row.elements, row.graphBytes / row.elements);
        }

        System.out.printf("%n  blob   = codec.encode().length, == codec.sizeOf() (asserted). The weight the cache%n");
        System.out.printf("           stores for an entry -- for the decoded half AND the lazy half.%n");
        System.out.printf("  graph  = retained heap of one decoded Version: what a version() entry really holds.%n");
        System.out.printf("  lazy   = retained heap of one blob-backed snapshot, each over its own copy of the%n");
        System.out.printf("           bytes: what a lazySnapshotAt() entry really holds (array + offset index).%n");
        System.out.printf("  graph/blob is the error in residentBytes for the decoded half. ADR 0017 5.2 puts it%n");
        System.out.printf("  at about 4x, from the embedder's heap dump: 1,476 B/element resident / 372 encoded.%n");
        System.out.printf("  HEAP SAMPLES ARE NOISY: read the ratios as a scaling law, not as exact bytes.%n");

        guardTheShapes(rows);
    }

    /** What would still hold on another machine: the weights, the paths, and two orderings. */
    private void guardTheShapes(List<Row> rows) {
        for (Row row : rows) {
            // Exact, and the reason the ratio is the gauge's error rather than a curiosity: the cache weighs a
            // decoded entry at the serialized size, which is the blob's length to the byte.
            assertEquals(row.blobBytes, row.sizeOfBytes,
                    row.model + ": sizeOf must equal the encoded length, or the cache is not weighing a decoded "
                            + "entry at its blob's size and this ratio measures nothing about residentBytes");

            // Anti-vacuity: an arm that took the other path would make the ratio 1.0 and read as a finding.
            assertEquals(InMemoryProject.class.getSimpleName(), row.eagerPath,
                    row.model + ": the decoded arm did not produce a resident graph");
            assertEquals(BlobBackedProject.class.getSimpleName(), row.lazyPath,
                    row.model + ": the lazy arm did not produce a blob-backed project");

            assertTrue(row.graphBytes > row.blobBytes,
                    row.model + ": a decoded graph must retain more than the blob it came from ("
                            + row.graphBytes + " vs " + row.blobBytes + ")");
            assertTrue(row.lazyBytes < row.graphBytes,
                    row.model + ": a blob-backed snapshot must retain less than a decoded graph -- that is the "
                            + "premise ADR 0017 phase 6 rests on (" + row.lazyBytes + " vs " + row.graphBytes + ")");

            // NOT ASSERTED, AND ONE OF THEM HAS AN EXACT FLOOR. `lazyBytes >= blobBytes` must hold -- each copy
            // clones the array -- and a run of this test at 231 elements reported 0.80x it. 8 copies of a 34 KB
            // array is 275 KB and a post-GC Runtime sample does not resolve it, which is the useful fact: it
            // bounds this method's precision rather than indicting the code. Nor is `graphBytes > 4 *
            // blobBytes` asserted, although the measured margin is 7.9-10.7x: 4x is ADR 0017's number for the
            // embedder's model, and the javadoc above shows it does not transfer -- pinning it here would make
            // these fixtures answerable for another model's element sizes.
        }
    }

    private record Row(String model, int elements, long blobBytes, long sizeOfBytes, long graphBytes,
                       long lazyBytes, String eagerPath, String lazyPath) {
    }

    private Row measure(GutenbergFixture fx) throws IOException {
        String project = "ratio-" + fx.elementCount();
        Encoded encoded = encode(project, fx);
        byte[] blob = encoded.blob();

        long base = usedHeapAfterGc();
        List<Version> graphs = new ArrayList<>(copies);
        for (int i = 0; i < copies; i++) {
            graphs.add(codec.decode(project, blob));
        }
        long graphHeap = usedHeapAfterGc() - base;
        String eagerPath = graphs.get(0).snapshot().stateOwned().getClass().getSimpleName();
        Reference.reachabilityFence(graphs);
        graphs = null; // out of the next baseline, and out of the way of its allocations

        base = usedHeapAfterGc();
        List<Snapshot> lazy = new ArrayList<>(copies);
        for (int i = 0; i < copies; i++) {
            lazy.add(codec.lazySnapshot(project, blob.clone()).orElseThrow());
        }
        long lazyHeap = usedHeapAfterGc() - base;
        String lazyPath = lazy.get(0).stateOwned().getClass().getSimpleName();
        Reference.reachabilityFence(lazy);

        return new Row(fx.label() + " (" + fx.elementCount() + " el)", fx.elementCount(), blob.length,
                encoded.sizeOf(), graphHeap / copies, lazyHeap / copies, eagerPath, lazyPath);
    }

    private record Encoded(byte[] blob, long sizeOf) {
    }

    /**
     * Encodes one shared version and lets everything that built it go unreachable: the store, the engine and the
     * live {@code Project} must not be resident across the baselines below, or they land in the first delta.
     */
    private Encoded encode(String project, GutenbergFixture fx) throws IOException {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        Version shared = new VersioningEngine(store, 25).share(project, fx.copy(), LOG);
        return new Encoded(codec.encode(project, shared), codec.sizeOf(project, shared));
    }

    private void warmUp(GutenbergFixture fx) throws IOException {
        Encoded encoded = encode("warm-up", fx);
        for (int i = 0; i < 5; i++) {
            assertTrue(codec.decode("warm-up", encoded.blob()).hasSnapshot());
            assertTrue(codec.lazySnapshot("warm-up", encoded.blob().clone()).isPresent());
        }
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

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1f KB", bytes / 1024.0);
    }
}
