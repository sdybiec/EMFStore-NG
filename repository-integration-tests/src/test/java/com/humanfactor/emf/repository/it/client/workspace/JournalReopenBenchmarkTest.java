package com.humanfactor.emf.repository.it.client.workspace;

import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.LIBRARY;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.count;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.ms;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.seed;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.stat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectProjection;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>What reopening a desktop workspace costs after a long snapshot journal, against reopening the same content from
 * a fresh checkpoint.</b>
 *
 * <p>Since 2026-12-09 each sync appends its delta to {@code state.journal} instead of rewriting {@code state.snap},
 * and only an open folds the journal back into a checkpoint — when it has passed a quarter of the checkpoint's bytes
 * or 256 entries. So the journal an open replays is bounded by how many syncs a session made, not by those
 * thresholds: a workbench left open for a week of syncs reopens across all of them, once, and the next open does
 * not. This prices that one open.
 *
 * <h2>How</h2>
 * A library of {@code vellum.bench.books} books (default 100,000) is shared, checked out and made durable through
 * {@link FilesystemWorkspaceStore}, and every open goes through the projection the workbench installs, so the live
 * model is built as it is there. For each journal shape a fresh session takes {@code n} fast-forward updates of
 * another user's retitles — the real sync path, so every entry is one the store wrote — and closes. Then, in this
 * order, each timed as one {@code open}:
 * <ol>
 *   <li><b>journaled</b>, three times, with compaction held off so each open replays the whole journal and leaves it
 *       in place for the next;</li>
 *   <li><b>folding</b>, three times, each from a copy of the same files, with compaction forced: the open a user
 *       actually gets after a long session, which replays and then writes a new checkpoint;</li>
 *   <li><b>checkpoint</b>, three times: the same content from the checkpoint the last fold wrote, with an empty
 *       journal. This is the control, and it runs on the same files minutes from the others.</li>
 * </ol>
 * Each open also reports the collection time the JVM charged to it, so a slow sample can be told apart from one a
 * pause landed in.
 * The shapes are {@code vellum.bench.journalEntries} single-retitle updates (default 16, 256 and 1,024 entries) and
 * {@code vellum.bench.bulkUpdates} updates of {@code vellum.bench.bulkOps} retitles each (default 8 of 25,000),
 * so both the entry count and the byte count are varied.
 *
 * <h2>The guards</h2>
 * <ol>
 *   <li>Every update updated, so no journal is short because a sync did nothing.</li>
 *   <li>A journaled open replayed its journal and left it, a folding open left none, and a checkpoint open started
 *       with none — so each row times the open it is named after.</li>
 *   <li>Every open, of every kind, is at the last update's version, holds every element, and carries the latest title
 *       of every book any update retitled — so the journal being timed is one that rebuilds the base, and the fold
 *       wrote a checkpoint that does.</li>
 * </ol>
 * No time is asserted. Medians are reported with their range; one run is one sample (CLAUDE.md, Timing).
 */
class JournalReopenBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.ofEpochSecond(2_000), "edit");
    private static final String PROJECT = "reopen-bench";
    private static final String COMPACT_ENTRIES = "vellum.snapshotJournal.compactEntries";
    private static final String COMPACT_BYTES = "vellum.snapshotJournal.compactBytes";
    /** The workbench's projection for a project whose Model node names {@link BenchLibrary#LIBRARY}. */
    private static final ProjectProjection LIVE = base -> StructuredEmfProject.of(base, List.of(LIBRARY));

    private static final int SERVER_SNAPSHOT_INTERVAL = 1_024;

    @TempDir Path root;

    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void reopenCostAfterALongJournal() throws IOException {
        int books = Integer.getInteger("vellum.bench.books", 100_000);
        int bulkUpdates = Integer.getInteger("vellum.bench.bulkUpdates", 8);
        int bulkOps = Integer.getInteger("vellum.bench.bulkOps", 25_000);
        String entries = System.getProperty("vellum.bench.journalEntries", "16,256,1024");
        String savedEntries = System.getProperty(COMPACT_ENTRIES);
        String savedBytes = System.getProperty(COMPACT_BYTES);
        try {
            Bench bench = new Bench(books);
            // Each shape is printed as it finishes, so a run that dies part-way still reports what it measured.
            System.out.printf(Locale.ROOT, "BENCH reopen books=%d elements=%d snapshotBytes=%d first-open=%dms%n",
                    books, bench.elements, Files.size(bench.snap), bench.firstOpenMs);
            for (String n : entries.split(",")) {
                System.out.print(bench.shape(Integer.parseInt(n.trim()), 1));
            }
            System.out.print(bench.shape(bulkUpdates, bulkOps));
            System.out.print(bench.index());
        } finally {
            restore(COMPACT_ENTRIES, savedEntries);
            restore(COMPACT_BYTES, savedBytes);
        }
    }

    private final class Bench {
        final int books;
        /**
         * The server keeps a full snapshot every {@link #SERVER_SNAPSHOT_INTERVAL} versions rather than its default
         * five: at 628,146 elements a snapshot is hundreds of megabytes of heap, and the default had the container
         * kill the run part-way through the 1,024-entry shape. The server is not what this measures.
         */
        final RepositoryService service = new RepositoryService(
                new VersioningEngine(new InMemoryPersistenceProvider(), SERVER_SNAPSHOT_INTERVAL));
        final FilesystemWorkspaceStore store;
        final ProjectSpaceHandle handle;
        final Path snap;
        final Path journal;
        final int elements;
        final long firstOpenMs;
        /** The latest title of every book any update has retitled: what every open must carry. */
        final Map<String, String> titles = new HashMap<>();
        int edit;

        Bench(int books) throws IOException {
            this.books = books;
            service.share(PROJECT, seed(books), LOG);
            CheckoutResult checkout = service.checkout(PROJECT);
            Path dir = Files.createDirectories(root.resolve("b" + books));
            store = new FilesystemWorkspaceStore(dir);
            String slot = store.projectSlot(PROJECT, "local");
            handle = new ProjectSpaceHandle(PROJECT, "local", new ServerRef("s"), checkout.version(), slot);
            ProjectSpace space = new ProjectSpace(PROJECT, LIVE.project(checkout.project()), checkout.version());
            store.enableDurability(space, handle);
            store.writeSnapshot(slot, space.project().copy(), checkout.version());
            elements = count(space.project());
            space.close();
            snap = Path.of(slot).resolve("state.snap");
            journal = Path.of(slot).resolve("state.journal");
            // The first open of a JVM pays for loading the open path; it is reported, and kept out of every row.
            long t = System.nanoTime();
            store.open(handle, LIVE).close();
            firstOpenMs = ms(t);
        }

        /** One journal shape: {@code updates} fast-forward updates of {@code ops} retitles each, then the opens. */
        String shape(int updates, int ops) throws IOException {
            holdOffCompaction();
            assertEquals(0, journalBytes(), "a shape must start from an empty journal");
            ProjectSpace space = store.open(handle, LIVE);
            SynchronizationController controller = new SynchronizationController(service, space);
            long growStart = System.nanoTime();
            // RETRY-POLICY: none, and this is not a retry loop. One client takes one update per step from a server
            // that only this loop writes to, so head cannot move underneath it, and each update must succeed the first
            // time: the assertion below fails the run if one does not.
            for (int u = 0; u < updates; u++) {
                List<AbstractOperation> retitles = new ArrayList<>(ops);
                for (int k = 0; k < ops; k++) {
                    String id = "b" + (int) ((edit * 7_919L) % books);
                    String title = "theirs " + edit++;
                    retitles.add(new AttributeOperation(ModelElementId.fromString(id), "title", null, title));
                    titles.put(id, title);
                }
                service.commit(PROJECT, Branch.DEFAULT, new ChangePackage(retitles, LOG), LOG);
                assertEquals(UpdateResult.Status.UPDATED, controller.update().status(), "guard 1: update " + u);
            }
            long growMs = ms(growStart);
            VersionId head = space.baseVersion();
            space.close();
            long bytes = journalBytes();
            assertTrue(bytes > 0, "guard 2: the updates journaled nothing");

            Samples journaled = new Samples();
            for (int i = 0; i < 3; i++) {
                timedOpen(head, journaled);
                assertEquals(bytes, journalBytes(), "guard 2: a journaled open did not leave its journal in place");
            }
            // A fold is destructive, so each one after the first starts from a copy of the files the first started
            // from: three samples of the same fold, not one sample that a pause could decide.
            Path slot = snap.getParent();
            Path saved = copyTree(slot, root.resolve("fold-" + updates + "x" + ops));
            Samples folding = new Samples();
            for (int i = 0; i < 3; i++) {
                if (i > 0) {
                    deleteTree(slot);
                    copyTree(saved, slot);
                    assertEquals(bytes, journalBytes(), "the restored journal is not the one the first fold folded");
                }
                System.setProperty(COMPACT_ENTRIES, "0");
                timedOpen(head, folding);
                holdOffCompaction();
                assertEquals(0, journalBytes(), "guard 2: a folding open left a journal");
            }
            deleteTree(saved);
            Samples checkpoint = new Samples();
            for (int i = 0; i < 3; i++) {
                timedOpen(head, checkpoint);
                assertEquals(0, journalBytes(), "guard 2: a checkpoint open found a journal");
            }

            long replay = median(journaled.ms) - median(checkpoint.ms);
            long fold = median(folding.ms) - median(journaled.ms);
            return String.format(Locale.ROOT,
                    "BENCH   %5d entries x %6d ops  journal=%,d bytes (%.1f%% of checkpoint)  grown in %dms%n"
                            + "BENCH         journaled  %s  gc %s%n"
                            + "BENCH         folding    %s  gc %s%n"
                            + "BENCH         checkpoint %s  gc %s%n"
                            + "BENCH         replay = journaled - checkpoint = %dms (%.3f ms/entry, %.1f ms/MB);"
                            + " fold = folding - journaled = %dms%n",
                    updates, ops, bytes, 100.0 * bytes / Files.size(snap), growMs, stat(journaled.ms),
                    stat(journaled.gc), stat(folding.ms), stat(folding.gc), stat(checkpoint.ms), stat(checkpoint.gc),
                    replay, (double) replay / updates, replay / (bytes / 1_048_576.0), fold);
        }

        /** One timed open into {@code into}, with the collection time charged to it, then guard 3, untimed. */
        void timedOpen(VersionId head, Samples into) {
            long gc = gcMillis();
            long t = System.nanoTime();
            ProjectSpace opened = store.open(handle, LIVE);
            into.ms.add(ms(t));
            into.gc.add(gcMillis() - gc);
            try {
                assertEquals(head, opened.baseVersion(), "guard 3: the open is not at the last update's version");
                Project project = opened.project();
                assertEquals(elements, count(project), "guard 3: the open does not hold every element");
                for (Map.Entry<String, String> book : titles.entrySet()) {
                    assertEquals(book.getValue(),
                            project.element(ModelElementId.fromString(book.getKey())).getAttribute("title"),
                            "guard 3: the open lost a retitle of " + book.getKey());
                }
            } finally {
                opened.close();
            }
        }

        /**
         * What building the inverse-reference index at open would add to a reopen: three opens of the checkpoint,
         * each timed, then the index built and timed, then the heap it holds after a collection. The index answers
         * which elements refer to what a commit deleted; it is built on the first commit that needs it, and this is
         * the price of building it at open instead (design ledger, 2026-12-09).
         */
        String index() {
            holdOffCompaction();
            List<Long> openMs = new ArrayList<>();
            List<Long> indexMs = new ArrayList<>();
            List<Long> heapMb = new ArrayList<>();
            java.util.Set<ModelElementId> lib = java.util.Set.of(ModelElementId.fromString("lib"));
            for (int i = 0; i < 3; i++) {
                long t = System.nanoTime();
                ProjectSpace opened = store.open(handle, LIVE);
                openMs.add(ms(t));
                try {
                    long before = usedAfterCollection();
                    t = System.nanoTime();
                    java.util.Set<ModelElementId> referrers = opened.project().referrersOf(lib);
                    indexMs.add(ms(t));
                    heapMb.add((usedAfterCollection() - before) / 1_048_576);
                    assertEquals(1, referrers.size(), "the library's one referrer is the Model node naming it");
                } finally {
                    opened.close();
                }
            }
            return String.format(Locale.ROOT,
                    "BENCH   index at open: reopen %s   building the index %s (%.1f%% of the reopen)   heap it holds %s%n",
                    stat(openMs), stat(indexMs), 100.0 * median(indexMs) / median(openMs), stat(heapMb, " MB"));
        }

        long journalBytes() throws IOException {
            return Files.exists(journal) ? Files.size(journal) : 0;
        }
    }

    /** Wall-clock and collection milliseconds for a set of opens of one kind. */
    private static final class Samples {
        final List<Long> ms = new ArrayList<>();
        final List<Long> gc = new ArrayList<>();
    }

    private static long gcMillis() {
        long total = 0;
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += Math.max(0, collector.getCollectionTime());
        }
        return total;
    }

    private static Path copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Files.copy(p, to.resolve(from.relativize(p).toString()), StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        return to;
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                Files.delete(p);
            }
        }
    }

    private static void holdOffCompaction() {
        System.setProperty(COMPACT_ENTRIES, Integer.toString(Integer.MAX_VALUE));
        System.setProperty(COMPACT_BYTES, Long.toString(Long.MAX_VALUE));
    }

    /** Heap in use after asking for two collections: an estimate, good to a few megabytes at this size. */
    private static long usedAfterCollection() {
        for (int i = 0; i < 2; i++) {
            System.gc();
        }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    private static long median(List<Long> samples) {
        return samples.stream().mapToLong(Long::longValue).sorted().toArray()[samples.size() / 2];
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
