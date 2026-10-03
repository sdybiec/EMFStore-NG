package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.it.emf.GutenbergModel;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A performance benchmark for the <b>offline client workflow</b> against a real Extended Library model
 * (a {@link GutenbergModel} instance loaded through {@link EmfModelMapper}) — the flow that had no
 * performance coverage at all. Two workloads (spec §14.2, §7.4):
 *
 * <ul>
 *   <li><b>durable pending log</b> — isolates the offline-persistence primitive: how much does the
 *       per-record {@code fsync} in {@link ProjectSpace#enableDurability} cost versus an in-memory
 *       record, and how fast does {@link ProjectSpace#recover} read the log back and replay it.</li>
 *   <li><b>offline-commit cycle</b> — the full path a client takes after editing offline, broken into
 *       phases: check out / load the model, record N edits durably, reopen (recover from the log), and
 *       commit the pending set. Shows which phase dominates as model and change-set size scale.</li>
 * </ul>
 *
 * Opt-in (kept out of the normal suite); tunables have defaults:
 * <pre>mvn -q test -Dtest=OfflineWorkflowBenchmarkTest -Dvellum.bench=true</pre>
 * {@code -Dvellum.bench.modelBooks} (1000), {@code .changeSetOps} (200), {@code .cycles} (200),
 * {@code .logOps} (5000).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class OfflineWorkflowBenchmarkTest {

    private final int modelBooks = Integer.getInteger("vellum.bench.modelBooks", 1_000);
    private final int changeSetOps = Integer.getInteger("vellum.bench.changeSetOps", 200);
    private final int cycles = Integer.getInteger("vellum.bench.cycles", 200);
    private final int logOps = Integer.getInteger("vellum.bench.logOps", 5_000);
    private final int warmupCycles = Integer.getInteger("vellum.bench.warmupCycles", 40);

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "offline");

    private Project baseProject; // the checked-out gutenberg model
    private int elementCount;

    @BeforeEach
    void loadModel() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(rs, ecoreUri).get(0);
        XMIResource model = GutenbergModel.generate(pkg, rs, URI.createFileURI("gutenberg.xmi"), modelBooks);
        baseProject = mapper.toProject(model);
        elementCount = 0;
        for (ModelElementId ignored : baseProject.elementIds()) {
            elementCount++;
        }
    }

    @Test
    void benchmarkOfflineWorkflow(@TempDir Path work) {
        System.out.printf("%n=== Offline workflow benchmark (model %,d elements from %,d books; "
                        + "%,d ops/change-set) ===%n", elementCount, modelBooks, changeSetOps);
        durableLogWorkload(work.resolve("log"));
        offlineCommitWorkload(work.resolve("cycle"));
    }

    // ---- workload 1: the durable pending log ----------------------------------

    private void durableLogWorkload(Path base) {
        Path eachDir = base.resolve("each");
        Path groupDir = base.resolve("group");

        // In-memory record (no durability): the floor.
        long inMemNs = time(() -> recordBurst(new ProjectSpace("log", oneElementProject(), VersionId.of("base"))));

        // Sync-each: fsync after every op (the original behavior).
        long eachNs = time(() -> {
            ProjectSpace ps = new ProjectSpace("log", oneElementProject(), VersionId.of("base"));
            ps.enableDurability(eachDir, ProjectSpace.DurabilityMode.SYNC_EACH);
            recordBurst(ps);
        });

        // Group-commit: write every op, one fsync for the whole burst at the save point.
        long groupNs = time(() -> {
            ProjectSpace ps = new ProjectSpace("log", oneElementProject(), VersionId.of("base"));
            ps.enableDurability(groupDir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
            recordBurst(ps);
            ps.flush();
        });

        long logBytes = size(groupDir.resolve("pending.log"));
        long recoverNs = time(() -> ProjectSpace.recover(groupDir, oneElementProject()).close());

        System.out.printf("durable pending log (%,d ops):%n", logOps);
        System.out.printf("  in-memory record            %,10.0f ops/s%n", rate(logOps, inMemNs));
        System.out.printf("  sync-each (fsync per op)    %,10.0f ops/s   (%.0fx slower than in-memory)%n",
                rate(logOps, eachNs), (double) eachNs / inMemNs);
        System.out.printf("  group-commit (1 fsync)      %,10.0f ops/s   (%.0fx faster than sync-each)%n",
                rate(logOps, groupNs), (double) eachNs / groupNs);
        System.out.printf("  recover (readAll+replay)    %,10.0f ops/s   (%,d log bytes, %.0f bytes/op)%n",
                rate(logOps, recoverNs), logBytes, logBytes / (double) logOps);

        assertTrue(rate(logOps, groupNs) > rate(logOps, eachNs), "group-commit should beat sync-each");
    }

    private void recordBurst(ProjectSpace ps) {
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        for (int i = 0; i < logOps; i++) {
            recorder.setAttribute(ELEMENT, "f" + i, "v" + i);
        }
    }

    // ---- workload 2: the offline-commit cycle ---------------------------------

    private void offlineCommitWorkload(Path dir) {
        for (int i = 0; i < warmupCycles; i++) {
            offlineCommitCycle(dir, -1, new long[4]);
        }

        long[] checkout = new long[cycles];
        long[] record = new long[cycles];
        long[] recover = new long[cycles];
        long[] commit = new long[cycles];
        long[] total = new long[cycles];
        long wall = System.nanoTime();
        for (int i = 0; i < cycles; i++) {
            long[] phases = new long[4];
            offlineCommitCycle(dir, i, phases);
            checkout[i] = phases[0];
            record[i] = phases[1];
            recover[i] = phases[2];
            commit[i] = phases[3];
            total[i] = phases[0] + phases[1] + phases[2] + phases[3];
        }
        double wallSeconds = (System.nanoTime() - wall) / 1e9;

        Arrays.sort(total);
        System.out.printf("offline-commit cycle, group-commit (%,d cycles, %,d edits each, per-phase mean):%n",
                cycles, changeSetOps);
        System.out.printf("  checkout + load model     %8.2f ms%n", meanMs(checkout));
        System.out.printf("  record %,d edits (durable) %8.2f ms%n", changeSetOps, meanMs(record));
        System.out.printf("  reopen (recover from log) %8.2f ms%n", meanMs(recover));
        System.out.printf("  commit (encode + server)  %8.2f ms%n", meanMs(commit));
        System.out.printf("  ---- total cycle          %8.2f ms   (%,.1f cycles/s;  p50 %.2f  p95 %.2f  "
                        + "p99 %.2f ms)%n", meanMs(total), cycles / wallSeconds,
                ms(pct(total, 50)), ms(pct(total, 95)), ms(pct(total, 99)));
    }

    /** One full offline cycle against a fresh, independent server; fills {@code phases} with ns. */
    private void offlineCommitCycle(Path dir, int cycle, long[] phases) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());

        // Phase 0 — check out / load: the client holds a working copy; the server holds the base.
        long t = System.nanoTime();
        Project workingCopy = baseProject.copy();
        VersionId base = service.share("g", baseProject.copy(), log).id();
        phases[0] = System.nanoTime() - t;

        // Phase 1 — record N edits offline, durably (group-commit: write each, one fsync at the save point).
        t = System.nanoTime();
        ProjectSpace ps = new ProjectSpace("g", workingCopy, base);
        ps.enableDurability(dir, ProjectSpace.DurabilityMode.GROUP_COMMIT);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(ps);
        for (int j = 0; j < changeSetOps; j++) {
            ModelElementId book = ModelElementId.fromString("b" + (j % modelBooks));
            recorder.setAttribute(book, "title", "Edit " + cycle + "-" + j);
        }
        ps.flush(); // save point: one fsync makes the whole burst power-durable
        phases[1] = System.nanoTime() - t;

        // Closed before the reopen, for the reason given in EndToEndScenarioBenchmarkTest: two spaces on one
        // workspace directory, which `PendingLogHeldElsewhereException` refuses. Outside both timers.
        ps.close();

        // Phase 2 — reopen: recover base + pending from the durable log.
        t = System.nanoTime();
        ProjectSpace recovered = ProjectSpace.recover(dir, baseProject.copy());
        phases[2] = System.nanoTime() - t;

        // Phase 3 — commit the recovered pending set.
        t = System.nanoTime();
        CommitResult result = new SynchronizationController(service, recovered).commit(log);
        phases[3] = System.nanoTime() - t;
        if (cycle >= 0) {
            assertEquals(CommitResult.Status.COMMITTED, result.status());
        }
        recovered.close();
    }

    // ---- fixtures / helpers ---------------------------------------------------

    private static final ModelElementId ELEMENT = ModelElementId.fromString("e");

    private static InMemoryProject oneElementProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ELEMENT, "T"));
        return p;
    }

    private static long time(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return System.nanoTime() - t;
    }

    private static double rate(long ops, long ns) {
        return ops / (ns / 1e9);
    }

    private static double meanMs(long[] ns) {
        long sum = 0;
        for (long v : ns) {
            sum += v;
        }
        return sum / (double) ns.length / 1e6;
    }

    private static long pct(long[] sorted, double p) {
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static double ms(long ns) {
        return ns / 1e6;
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (Exception e) {
            return 0;
        }
    }
}
