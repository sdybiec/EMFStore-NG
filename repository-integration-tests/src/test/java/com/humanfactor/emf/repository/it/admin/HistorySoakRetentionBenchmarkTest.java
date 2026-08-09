package com.humanfactor.emf.repository.it.admin;

import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.retention.InMemoryArchiveSink;
import com.humanfactor.emf.repository.admin.retention.MaxHistoryLengthRetentionPolicy;
import com.humanfactor.emf.repository.admin.retention.RetentionExecutor;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.api.backup.IntegrityReport;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Long-history soak &amp; retention/compaction</b> (spec §6.2, §13.2): a repository accumulates versions
 * for its whole lifetime, so two questions matter that a single-session benchmark can't answer — how does
 * cost grow as history piles up, and does retention bound it? Two parts:
 *
 * <ul>
 *   <li><b>soak</b> — grow one branch to many versions, sampling at checkpoints the resolve-head time
 *       (bounded by the snapshot interval) and the total serialized storage (which grows ~linearly with the
 *       version count, snapshots dominating).</li>
 *   <li><b>retention/compaction</b> — run the {@link RetentionExecutor} with a
 *       {@link MaxHistoryLengthRetentionPolicy}: measure the compaction time, the storage it reclaims, and —
 *       the safety invariant — that the head still resolves to the <em>identical</em> model afterward, over a
 *       structurally sound store.</li>
 * </ul>
 *
 * The takeaway: unbounded history grows storage without bound while keeping resolve flat; retention trades a
 * one-off compaction pass for a bounded store, losing only old interior history, never the head's state.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=HistorySoakRetentionBenchmarkTest -Dvellum.bench=true}
 * ({@code -Dvellum.bench.large=true} adds the real dataset — run it with {@code -DargLine=-Xmx2g}). Tunables:
 * {@code -Dvellum.bench.versions} (800), {@code .snapshotInterval} (5), {@code .keep} (100).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class HistorySoakRetentionBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 1_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versionsKnob = Integer.getInteger("vellum.bench.versions", 800);
    private final int intervalKnob = Integer.getInteger("vellum.bench.snapshotInterval", 5);
    private final int keepKnob = Integer.getInteger("vellum.bench.keep", 100);

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "soak");
    private final BinaryVersionCodec codec = new BinaryVersionCodec();

    @Test
    void benchmarkHistorySoakAndRetention() throws Exception {
        soakAndCompact(GutenbergFixture.small(smallBooks), versionsKnob, intervalKnob, keepKnob);
        if (includeLarge) {
            // The real 30k-element model makes every snapshot ~8 MB, so use a wide interval and fewer versions
            // to keep retained snapshots in memory; the shape of the soak/retention story is unchanged.
            soakAndCompact(GutenbergFixture.real(), Math.min(300, versionsKnob), 25, 50);
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }
    }

    private void soakAndCompact(GutenbergFixture fx, int versions, int interval, int keep) {
        InMemoryPersistenceProvider store = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(store, interval);
        ModelElementId bookId = fx.bookIds().get(0);
        VersionId v0 = engine.share("h", fx.copy(), log).id();

        System.out.printf("%n==== history soak: %s — %,d elements, snapshot interval %d ====%n",
                fx.label(), fx.elementCount(), interval);
        System.out.printf("  %-10s %-11s %-13s %-14s%n", "versions", "snapshots", "storage", "resolve head");

        // ---- Part A: soak — grow the branch, sampling growth at checkpoints ----
        int[] checkpoints = {versions / 4, versions / 2, 3 * versions / 4, versions};
        int committed = 0;
        VersionId head = v0;
        for (int cp : checkpoints) {
            while (committed < cp) {
                head = engine.commit("h", Branch.DEFAULT, retitle(bookId, committed), log).id();
                committed++;
            }
            System.out.printf("  %-10d %-11d %-13s %-14s%n", committed, countSnapshots(store),
                    humanBytes(storageBytes(store)), String.format("%.2f ms", timeResolve(engine, head)));
        }

        // ---- Part B: retention / compaction ----
        long storageBefore = storageBytes(store);
        int versionsBefore = store.versionCount("h");
        Project stateBefore = engine.resolve("h", head);
        String titleBefore = (String) stateBefore.element(bookId).getAttribute("title");
        int elementsBefore = elementCount(stateBefore);

        // Snap the retained window to a snapshot boundary: the executor guarantees head resolvability, so a
        // re-baseline must begin at a snapshot (a self-contained anchor), not mid-chain. Aligning keep retains
        // a few extra versions and makes the oldest retained version a valid new root.
        int cutoff = Math.max(1, versionsBefore - keep);
        int alignedKeep = keep + cutoff % interval;

        long t0 = System.nanoTime();
        RetentionExecutor.Report report = new RetentionExecutor(store, new InMemoryArchiveSink(), new InMemoryAuditLog())
                .execute("h", Branch.DEFAULT, new MaxHistoryLengthRetentionPolicy(alignedKeep));
        double compactMs = (System.nanoTime() - t0) / 1e6;

        // Safety invariant: the head still resolves to the identical model over a structurally sound store.
        Project stateAfter = engine.resolve("h", head);
        assertEquals(titleBefore, stateAfter.element(bookId).getAttribute("title"), "head state must survive prune");
        assertEquals(elementsBefore, elementCount(stateAfter), "head element count must survive prune");
        IntegrityReport integrity = new IntegrityVerifier(store).verify();
        assertTrue(integrity.ok(), "the pruned store must stay structurally sound: " + integrity.problems());
        assertTrue(report.total() > 0, "retention should prune old interior history");

        long storageAfter = storageBytes(store);
        System.out.printf("  retention(keep=%d): pruned %d + gc'd %d in %.2f ms — "
                        + "versions %,d→%,d, storage %s→%s (%.0f%% reclaimed), head resolves identical%n",
                alignedKeep, report.pruned().size(), report.orphansCollected().size(), compactMs,
                versionsBefore, store.versionCount("h"), humanBytes(storageBefore), humanBytes(storageAfter),
                (1 - storageAfter / (double) storageBefore) * 100);
    }

    // ---- helpers --------------------------------------------------------------

    private ChangePackage retitle(ModelElementId book, int v) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, "t" + v)), log);
    }

    private long storageBytes(InMemoryPersistenceProvider store) {
        long total = 0;
        for (Version v : store.versions("h")) {
            total += codec.encode("h", v).length;
        }
        return total;
    }

    private static int countSnapshots(InMemoryPersistenceProvider store) {
        int n = 0;
        for (Version v : store.versions("h")) {
            if (v.hasSnapshot()) {
                n++;
            }
        }
        return n;
    }

    private double timeResolve(VersioningEngine engine, VersionId head) {
        engine.resolve("h", head); // warmup
        long t = System.nanoTime();
        engine.resolve("h", head);
        return (System.nanoTime() - t) / 1e6;
    }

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
}
