package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>How many times a run of commits materialises the whole project</b> — the before-figure for a one-slot
 * handoff of the just-committed state, taken before anything is built.
 *
 * <h2>The question</h2>
 *
 * <p>{@code RepositoryService.commit} materialises the project in two circumstances, and they are not the same
 * circumstance:
 *
 * <ul>
 *   <li>a <b>governed</b> project resolves on <em>every</em> commit, because enforcing the metamodel means
 *       validating the state the change would produce, and that state has to exist to be validated;</li>
 *   <li>an <b>ungoverned</b> project resolves only when a snapshot is <em>due</em>, because
 *       {@code elementIdsAt} answers the structural validator from an index and
 *       {@code prepareSnapshotResolving} skips the resolve entirely when {@code !pending.due()}.</li>
 * </ul>
 *
 * <p>So the proposed handoff — keep the state a commit produced, hand it to the next commit on the same branch,
 * one object mutated in place instead of N resolves — removes resolves, and therefore pays more on a governed
 * project than an ungoverned one. <b>That ratio is the thing worth measuring before writing the handoff</b>,
 * because it decides whether the handoff is a large win or a rounding error, and the answer depends on a
 * governance decision nobody has taken yet.
 *
 * <p><b>The ratio was predicted here as about <em>interval</em> and it is not.</b> In resolve counts it is
 * larger than the interval — 31 against 2 at interval 25 — and in allocated bytes, which is the term that
 * actually hurts, it is <b>4.5</b>, because an ungoverned commit at a wide interval still pays for an index
 * pass, a change package and a version row on every commit, and pays for a snapshot capture and digest on the
 * two where one is due. A resolve is the largest single term in a commit and it is not the only one, so the
 * count ratio overstates the heap ratio by about six times. The prediction is left standing above with this
 * correction under it, because a guess that was off by that much is worth keeping visible.
 *
 * <h2>Why a permissive validator is the right instrument and not a cheat</h2>
 *
 * <p>The governed arm installs a validator that returns no violations. That deliberately understates
 * {@code schema.validate}, which on a real metamodel does real work — and it isolates exactly what the handoff
 * would remove, which is the <b>resolve and the apply</b>, not the validation. A real schema would make the
 * governed rows slower and would not change the resolve counts by one, because the count is decided by the shape
 * of the commit path and not by what the validator concludes.
 *
 * <h2>How to read the numbers</h2>
 *
 * <h2>The before-figure, measured</h2>
 *
 * <p>Two sizes on this project's build machine, 8 edits a commit. Resolve <em>counts</em> are a property of the
 * commit path and are the same at both sizes; what a resolve <em>costs</em> is not, which is why the small run
 * alone would have been misleading.
 *
 * <pre>
 *   47 elements, 60 commits          4,601 elements, 30 commits
 *   interval  resolves  KB/commit    interval  resolves    KB/commit
 *   ungoverned  1    61      217     ungoverned  1    31       15,229
 *   governed    1    61      210     governed    1    31       15,015
 *   ungoverned  5    13       74     ungoverned  5     7        3,265
 *   governed    5    61       99     governed    5    31        5,633
 *   ungoverned 25     3       45     ungoverned 25     2          816
 *   governed   25    61       76     governed   25    31        3,679
 * </pre>
 *
 * <p>Read the bottom pair, because it is where the two policies differ most: at interval 25 an ungoverned commit
 * resolves on 2 commits in 30 and allocates <b>816 KB</b>; a governed one resolves on all 30 and allocates
 * <b>3,679 KB</b>. <b>Governance costs 4.5 times the transient heap per commit</b>, and the difference —
 * about 2.9 MB over 4,601 elements, <b>roughly 0.6 KB an element a commit</b> — is the resolve and the apply,
 * which is exactly what a handoff of the committed state would remove. On a half-million-element project that
 * term is hundreds of megabytes of garbage per commit; it scales with the element count, so the only sound way
 * to read it across to a real library is per element, not as this total.
 *
 * <p>The small run's answer is 60 of 61 resolves removable and a difference measured in tens of kilobytes —
 * a rounding error. <b>The handoff is worth building for large projects and not for small ones</b>, and
 * governance moves the line: without it, a wide interval has already removed 28 of the 30 resolves, so the
 * handoff is competing with {@code due()} rather than adding to it.
 *
 * <h2>The extra resolve, which is neither governance nor the interval</h2>
 *
 * <p>Every arm resolves <b>one more time than its shape predicts</b> — 61 for 60 governed commits, 13 for 60
 * ungoverned commits at interval 5 — and the extra one is always the first commit. It is not governance and not
 * the snapshot interval: it is {@code elementIdsAt} filling its one-entry id index, which misses on the first
 * commit of a project in a process and resolves to answer §14.1's structural check. Its own javadoc predicts
 * exactly this ("expect one per project per process"), and {@code RepositoryService.elementIdIndexMisses()}
 * counts it, so this is measured here rather than inferred: the <b>misses</b> column is that counter, and the
 * assertions subtract it instead of carrying slop. A handoff of the committed state would not remove it — the
 * index miss happens on a base this process has never seen, which is the one commit no predecessor can hand
 * anything to.
 *
 * <p>Resolves are counted from {@code PerformanceMetrics.resolveReplayDepth().count()} — the engine records one
 * observation per {@code resolve}, so this is an exact count rather than an estimate, and it needs no production
 * change to obtain. Bytes are {@code getThreadAllocatedBytes}, which counts what the thread asked for whether or
 * not it survived: the right unit for garbage, and deterministic where a heap sample is not.
 *
 * <p><b>The assertions are shapes, not thresholds</b>, following {@code WhatTheIndexPassAllocatesTest}: a byte
 * count is machine-specific and a threshold on one is a number pretending to be a claim. What is asserted is what
 * would still be true on another machine — that an ungoverned run resolves about once per snapshot interval, that
 * a governed run resolves once per commit, and that the governed run therefore allocates more.
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class ResolvesPerCommitBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "resolves per commit");

    /** Accepts everything: see the class javadoc on why this is the instrument and not a cheat. */
    private static final ModelValidator ACCEPTS_EVERYTHING = new ModelValidator() {
        @Override
        public List<Violation> validate(Project project) {
            return List.of();
        }
    };

    private final int versions = Integer.getInteger("vellum.bench.versions", 60);
    private final int editsPerCommit = Integer.getInteger("vellum.bench.editsPerCommit", 8);
    private final int books = Integer.getInteger("vellum.bench.books", 40);

    @Test
    void howOftenACommitMaterialisesTheWholeProject() throws Exception {
        GutenbergFixture fx = GutenbergFixture.small(books);

        System.out.printf("%n==== resolves per commit: the before-figure for a committed-state handoff ====%n");
        System.out.printf("     %s, %d elements, %d commits, %d edits per commit%n%n",
                fx.label(), fx.elementCount(), versions, editsPerCommit);
        System.out.printf("  %-11s %-9s %9s %7s %8s %11s %11s %10s%n",
                "governance", "interval", "resolves", "misses", "/commit", "MB alloc", "KB/commit", "ms/commit");

        List<Run> runs = new ArrayList<>();
        for (int interval : new int[] {1, 5, 25}) {
            for (boolean governed : new boolean[] {false, true}) {
                Run run = measure(fx, interval, governed);
                runs.add(run);
                System.out.printf("  %-11s %-9d %9d %7d %8.2f %11.1f %11.1f %10.2f%n",
                        governed ? "governed" : "ungoverned", interval, run.resolves, run.indexMisses,
                        run.resolves / (double) versions,
                        run.allocatedBytes / (1024.0 * 1024.0),
                        run.allocatedBytes / 1024.0 / versions,
                        run.meanCommitMs);
            }
        }

        System.out.printf("%n  What a one-slot handoff could remove, per run:%n");
        for (Run run : runs) {
            System.out.printf("    %-11s interval %-3d  %d resolves -> %d  (%d avoidable, %d not)%n",
                    run.governed ? "governed" : "ungoverned", run.interval,
                    run.resolves, run.indexMisses, run.resolves - run.indexMisses, run.indexMisses);
        }

        System.out.printf("%n  governed   = a conformance validator is installed, so commit resolves the base and%n");
        System.out.printf("               applies the package to validate the result -- on EVERY commit.%n");
        System.out.printf("  ungoverned = no validator; elementIdsAt answers the structural check from an index%n");
        System.out.printf("               and prepareSnapshotResolving resolves only when a snapshot is due.%n");
        System.out.printf("  resolves   = exact, from PerformanceMetrics.resolveReplayDepth().count().%n");
        System.out.printf("  misses     = of those resolves, how many were elementIdsAt filling its id index%n");
        System.out.printf("               (one per project per process, on the first commit). NOT removable by%n");
        System.out.printf("               a handoff: it happens on a base no predecessor commit has produced.%n");
        System.out.printf("  MB alloc   = getThreadAllocatedBytes over the commit calls only; building each%n");
        System.out.printf("               change package is outside the window, because it copies the project.%n");
        System.out.printf("  The validator returns no violations, so the governed rows are a FLOOR: a real schema%n");
        System.out.printf("  adds validation time and changes no resolve count.%n");

        guardTheShapes(runs);
    }

    /**
     * What would still be true on another machine.
     *
     * <p>No byte or millisecond threshold appears here. The claims are about counts, which are decided by the
     * shape of the commit path, and about one ordering that follows from them.
     */
    private void guardTheShapes(List<Run> runs) {
        for (Run run : runs) {
            assertEquals(1, run.indexMisses,
                    "elementIdsAt holds one entry per project at the branch head, so a straight run of commits on "
                            + "one branch should miss exactly once -- on the first. More than one means the index "
                            + "is not being hit and every commit is paying a resolve for a question about ids");
            long forTheCommits = run.resolves - run.indexMisses;
            if (run.governed) {
                assertEquals(versions, forTheCommits,
                        "a governed commit must resolve to validate the state it would produce, so a run of "
                                + versions + " commits resolves " + versions + " times at interval "
                                + run.interval + ", whatever the interval is");
            } else {
                assertEquals(versions / run.interval, forTheCommits,
                        "an ungoverned commit resolves only when a snapshot is due, so at interval "
                                + run.interval + " a run of " + versions + " commits resolves "
                                + versions / run.interval + " times");
            }
        }

        Run ungovernedWide = runs.stream()
                .filter(r -> !r.governed && r.interval == 25).findFirst().orElseThrow();
        Run governedWide = runs.stream()
                .filter(r -> r.governed && r.interval == 25).findFirst().orElseThrow();
        assertTrue(governedWide.resolves > ungovernedWide.resolves,
                "the whole point: at a wide interval, governance is what makes a commit materialise the project");
        assertTrue(governedWide.allocatedBytes > ungovernedWide.allocatedBytes,
                "and the resolves it adds are not free -- they are whole-project materialisations");
    }

    /** One arm: a fresh project, a run of commits, and what it cost. */
    private record Run(boolean governed, int interval, long resolves, long indexMisses, long allocatedBytes,
                       double meanCommitMs) {
    }

    private Run measure(GutenbergFixture fx, int interval, boolean governed) {
        String projectId = "rpc-" + (governed ? "gov" : "ung") + "-i" + interval + "-" + System.nanoTime();
        PerformanceMetrics metrics = new PerformanceMetrics();
        VersioningEngine engine =
                new VersioningEngine(new InMemoryPersistenceProvider(), interval).withMetrics(metrics);
        RepositoryService service = governed
                ? new RepositoryService(engine).withConformance(id -> Optional.of(ACCEPTS_EVERYTHING))
                : new RepositoryService(engine);

        VersionId head = engine.share(projectId, fx.copy(), LOG).id();
        long resolvesBefore = metrics.resolveReplayDepth().count();
        long missesBefore = service.elementIdIndexMisses();

        long allocated = 0;
        double commitMs = 0;
        for (int v = 0; v < versions; v++) {
            // Outside the measured window on purpose: the recorder mutates a scratch copy of the whole project,
            // which would swamp the commit's own allocation and measure the fixture instead of the subject.
            ChangePackage cp = edits(fx, v);

            long bytesBefore = allocatedBytes();
            long t0 = System.nanoTime();
            head = service.commit(projectId, Branch.DEFAULT, head, cp, LOG, null, null).id();
            commitMs += (System.nanoTime() - t0) / 1e6;
            allocated += allocatedBytes() - bytesBefore;
        }

        return new Run(governed, interval,
                metrics.resolveReplayDepth().count() - resolvesBefore,
                service.elementIdIndexMisses() - missesBefore,
                allocated, commitMs / versions);
    }

    private ChangePackage edits(GutenbergFixture fx, int seed) {
        ProjectSpace space = new ProjectSpace("bench", fx.copy(), VersionId.of("base"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        fx.applyEdits(recorder, editsPerCommit, seed);
        return new ChangePackage(new ArrayList<>(space.pendingOperations()), LOG);
    }

    /** What this thread asked for, survived or not — the right unit for garbage. */
    private static long allocatedBytes() {
        com.sun.management.ThreadMXBean threads =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        return threads.getThreadAllocatedBytes(Thread.currentThread().getId());
    }
}
