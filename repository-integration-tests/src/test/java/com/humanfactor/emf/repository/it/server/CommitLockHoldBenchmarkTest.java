package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What option B's digest costs a project's readers, and what moving it off the write lock gives back.</b>
 *
 * <h2>The quantity being measured is availability, not throughput</h2>
 * {@code CommitPathDigestBenchmarkTest} priced the digest against the commit critical section and settled option
 * A. It did not ask the question that decides whether option B's placement is acceptable: <b>who is blocked while
 * the digest is computed, and for how long.</b> {@code VersioningEngine.append} held the project's exclusive
 * write lock across the canonicalise-and-hash, so at every snapshot version every checkout, update and history
 * walk of that project waited for it — a latency spike invisible to any throughput number, because the commits
 * themselves were not slower in aggregate.
 *
 * <p>So the probe is a reader, and it is deliberately the <b>cheapest read in the engine</b>:
 * {@code versionCount}, which takes the per-project read lock and then does almost nothing. Its latency is
 * therefore very nearly the exclusion itself. A probe that resolved a version instead would bury a 200&nbsp;ms
 * stall inside its own 40&nbsp;ms of work and report a ratio rather than a stall.
 *
 * <h2>What the two arms are</h2>
 * <ul>
 *   <li><b>in-lock</b> — {@code engine.commit(project, branch, cp, log, null)}: the snapshot is resolved,
 *       captured and digested inside the write lock, as option B originally shipped. The explicit
 *       {@code null} is load-bearing — the overload without it prepares on the caller's behalf.</li>
 *   <li><b>prepared</b> — {@code prepareSnapshot(...)} before {@code engine.commit(..., prepared)}: the same
 *       work, done before the lock is taken.</li>
 * </ul>
 *
 * <p><b>The prepared arm does strictly more total work</b>, since it resolves the base itself rather than
 * reusing the resolve the engine was going to do anyway. That is the honest shape of the change: the cost is
 * relocated, not removed, and the writer still pays it. What stops paying is every reader of the project. A
 * benchmark that reported only total time would make this change look like a regression.
 *
 * <h2>The guards, because a timing test that asserts nothing is a print statement</h2>
 * <ol>
 *   <li><b>Both arms stored the same digests at the same versions.</b> If they diverge the arms are not two
 *       paths to one result and no comparison between them means anything.</li>
 *   <li><b>The prepared arm never fell back.</b> A fallback silently runs the in-lock path, which would make
 *       the arms identical and the result a coincidence.</li>
 *   <li><b>The reader really ran</b> — a sample floor, so an arm whose probe thread died cannot report a
 *       flattering maximum of zero.</li>
 *   <li><b>The stall is explained by the digest</b>, on every model whose digest is above the scheduler noise
 *       floor: the in-lock arm's worst stall is at least half the digest, and the prepared arm's is under half.
 *       Tying the assertion to the measured mechanism is what stops it from being a threshold picked to pass.</li>
 *   <li><b>At least one model cleared that floor.</b> Without this the suite could skip every strict assertion
 *       and still report success — a test that asserted nothing, which is the failure mode these guards exist
 *       for.</li>
 * </ol>
 *
 * <p>Opt-in: {@code mvn -q -pl repository-integration-tests test -Dtest=CommitLockHoldBenchmarkTest
 * -Dvellum.bench=true} ({@code -Dvellum.bench.large=true} adds the real dataset). Tunables:
 * {@code -Dvellum.bench.versions} (22), {@code -Dvellum.bench.snapshotInterval} (5),
 * {@code -Dvellum.bench.editsPerCommit} (8).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class CommitLockHoldBenchmarkTest {

    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versions = Integer.getInteger("vellum.bench.versions", 22);
    private final int interval = Integer.getInteger("vellum.bench.snapshotInterval", 5);
    private final int editsPerCommit = Integer.getInteger("vellum.bench.editsPerCommit", 8);

    /**
     * Below this, a stall and a scheduler hiccup are the same size and the strict assertion cannot decide. The
     * rows are still measured and printed; only the assertion stands down, and guard 5 makes sure it does not
     * stand down everywhere.
     */
    private static final double NOISE_FLOOR_MS = 10.0;

    /**
     * The probe yields between reads rather than sleeping. {@code parkNanos(100_000)} was the first attempt and
     * rounds up to the platform's timer granularity — around a millisecond here — which on the smallest model
     * left 32 samples across a 30&nbsp;ms run. Too coarse to be sure the probe was even looking when a snapshot
     * commit happened. A yield keeps the reader off the lock often enough for the writer to take it while
     * sampling fine enough to catch the stall.
     */
    private static void probeGap() {
        Thread.yield();
    }

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "lock-hold");

    @Test
    void whatTheSnapshotDigestCostsAProjectsReaders() throws Exception {
        System.out.printf("%n==== reader stall while a snapshot version is digested ====%n");
        System.out.printf("     %d versions, snapshot interval %d, %d edits per commit%n%n",
                versions, interval, editsPerCommit);
        // Not p99. With a yielding probe there are thousands of samples and only a handful of snapshot
        // commits, so the 99th percentile misses the stall completely and prints 0.00 on both arms — a summary
        // statistic that hides the entire effect. The right companion to the maximum for a rare event is how
        // many reads were hit at all.
        System.out.printf("  %-30s %9s %11s %9s %10s %9s %9s%n",
                "model", "digest", "in-lock", "prep", "in-lock max", "prep max", "prep>5ms");

        int modelsAsserted = 0;
        for (int books : new int[] {200, 1_000, 5_000}) {
            modelsAsserted += measure(GutenbergFixture.small(books));
        }
        if (includeLarge) {
            modelsAsserted += measure(GutenbergFixture.real());
        } else {
            System.out.printf("%n  (real dataset skipped — add -Dvellum.bench.large=true)%n");
        }

        // Guard 5. Every strict assertion below is conditional on clearing the noise floor, so without this the
        // whole suite could pass having compared nothing.
        assertTrue(modelsAsserted > 0,
                "no model's digest cleared the " + NOISE_FLOOR_MS + " ms noise floor, so every strict assertion "
                        + "stood down and this run proved nothing. Raise the model size rather than the floor.");
        System.out.printf("%n  %d of the measured models cleared the noise floor and were asserted.%n",
                modelsAsserted);
    }

    /** Measures one model on both arms, prints its row, and returns 1 if it was strict-asserted, else 0. */
    private int measure(GutenbergFixture fx) {
        double digestMs = digestCost(fx);

        // Each arm is run twice and only the second is reported. The first commits of a run pay JIT the later
        // ones do not, and a maximum is exactly the statistic a cold start corrupts — an under-warmed in-lock
        // arm would inflate the number this test hopes to see, which is the direction a measurement must never
        // be allowed to favour.
        run(fx, false);
        Arm inLock = run(fx, false);
        run(fx, true);
        Arm prepared = run(fx, true);

        System.out.printf("  %-30s %8.2f %10.2f %9.2f %10.2f %9.2f %9d%n",
                fx.label(), digestMs, inLock.stallMs, prepared.stallMs, inLock.maxStallMs,
                prepared.maxStallMs, prepared.stalledOver5ms);

        // Guard 1: two paths to one result, or no comparison at all.
        assertEquals(inLock.digests, prepared.digests,
                "the two arms stored different digests, so they are not two paths to the same result and the "
                        + "stall comparison between them is meaningless");
        // Guard 2: an arm that fell back measured the other arm.
        assertEquals(0, prepared.fallbacks,
                "the prepared arm fell back to the in-lock path " + prepared.fallbacks + " time(s), so it "
                        + "measured the path it was supposed to be the alternative to");
        // Guard 3: a dead probe reports a flattering zero.
        assertTrue(inLock.samples >= versions && prepared.samples >= versions,
                "the reader probe took fewer samples (in-lock " + inLock.samples + ", prepared "
                        + prepared.samples + ") than there were commits (" + versions + "), so it was not "
                        + "sampling throughout the run and a maximum over it means little. Note this guard only "
                        + "catches a probe that died or stalled: a live probe that happened to miss every "
                        + "snapshot commit is caught by the stall-versus-digest guard below, not here.");

        if (digestMs < NOISE_FLOOR_MS) {
            return 0;
        }
        // Guard 4: the stall has to be explained by the digest, not merely smaller on one arm than the other.
        assertTrue(inLock.stallMs > digestMs / 2,
                "the in-lock arm's snapshot-commit reader stall was " + String.format("%.2f", inLock.stallMs)
                        + " ms against a " + String.format("%.2f", digestMs) + " ms digest. The stall is supposed "
                        + "to be the digest; a stall this far below it means the digest is not where the "
                        + "exclusion is, and the rest of this test is measuring something else.");
        assertTrue(prepared.stallMs < digestMs / 2,
                "the prepared arm's snapshot-commit reader stall was " + String.format("%.2f", prepared.stallMs)
                        + " ms against a " + String.format("%.2f", digestMs) + " ms digest — the digest is still "
                        + "inside the write lock, which is the whole thing this path exists to avoid");
        assertTrue(inLock.stallMs > prepared.stallMs * 3,
                "the in-lock arm stalled readers " + String.format("%.2f", inLock.stallMs) + " ms and the "
                        + "prepared arm " + String.format("%.2f", prepared.stallMs) + " ms. Both halves of "
                        + "guard 4 can pass on a model where the digest is small and the difference is noise; "
                        + "this asserts the effect is a multiple rather than a margin.");
        return 1;
    }

    /** One arm: commits {@code versions} times while a reader probes, and reports what the reader saw. */
    private Arm run(GutenbergFixture fx, boolean prepare) {
        String projectId = "lock-" + fx.label().replaceAll("\\W+", "-") + "-" + System.nanoTime();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), interval);
        engine.share(projectId, fx.copy(), log);

        AtomicBoolean running = new AtomicBoolean(true);
        List<Long> stalls = Collections.synchronizedList(new ArrayList<>());
        Thread probe = new Thread(() -> {
            while (running.get()) {
                long t0 = System.nanoTime();
                engine.versionCount(projectId); // read lock, then nothing: the latency is the exclusion
                stalls.add(System.nanoTime() - t0);
                probeGap();
            }
        }, "reader-probe");
        probe.setDaemon(true);
        probe.start();

        List<String> digests = new ArrayList<>();
        for (int v = 0; v < versions; v++) {
            VersionId head = engine.requireBranch(projectId, Branch.DEFAULT).head();
            ChangePackage cp = edits(fx, v);
            Version created;
            if (prepare) {
                Project base = engine.resolve(projectId, head);
                created = engine.commit(projectId, Branch.DEFAULT, cp, log,
                        engine.prepareSnapshot(projectId, Branch.DEFAULT, head, base, cp));
            } else {
                // Explicitly null, not the four-argument overload — that one now prepares for the caller, so
                // this arm would become a second copy of the other and the benchmark would compare a path with
                // itself. The two arms are only two arms because this argument says so.
                created = engine.commit(projectId, Branch.DEFAULT, cp, log, null);
            }
            if (created.snapshot() != null) {
                digests.add(created.id().value() + "=" + created.snapshot().stateDigest());
            }
        }

        running.set(false);
        try {
            probe.join(5_000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("probe join interrupted", interrupted);
        }

        List<Long> sorted = new ArrayList<>(stalls);
        Collections.sort(sorted);
        double max = sorted.isEmpty() ? 0 : sorted.get(sorted.size() - 1) / 1e6;
        int over5ms = (int) sorted.stream().filter(n -> n > 5_000_000L).count();
        // The reported stall is the MEDIAN OF THE TOP-K samples, where K is the number of snapshot commits this
        // run actually made. The run has K expected stall events, so the K largest samples are the ones that
        // should be them — and taking their median means one unrelated pause cannot set the number.
        //
        // The plain maximum, which is still printed, is not safe to assert on: the probe measures reader
        // latency, and reader latency includes garbage collection. The prepared arm allocates a deep copy per
        // snapshot commit, so its maximum sample was a 20 ms GC pause on the largest model — not lock
        // exclusion at all, but indistinguishable from it in a single number. A reader really did wait, so the
        // maximum is worth printing; it just cannot carry the claim about *where* the waiting comes from.
        int k = Math.max(1, digests.size());
        double stall = 0;
        if (!sorted.isEmpty()) {
            List<Long> top = sorted.subList(Math.max(0, sorted.size() - k), sorted.size());
            stall = top.get(top.size() / 2) / 1e6;
        }
        return new Arm(stall, max, over5ms, sorted.size(), digests, engine.preparedSnapshotFallbacks());
    }

    /**
     * The warm cost of one digest over <b>the state the engine digests</b> — the mechanism guard 4 ties the
     * stall to.
     *
     * <p><b>It digests an engine-resolved project, not {@code fx.copy()}, and that distinction was worth four
     * and a half times the answer.</b> The first version handed the fixture's own project straight to
     * {@code ProjectDigest.of} and reported 233&nbsp;ms where the reference benchmark reports 49.5&nbsp;ms for
     * the same model. The fixture's project comes from an EMF mapper; the state {@code append} digests has been
     * through a snapshot deep copy. Same model, different representation, very different encode cost — so the
     * original figure was a real measurement of an object that never reaches the commit path.
     *
     * <p>It mattered because guard 4 compares the stall against this number. The inflated value made a
     * correct 52&nbsp;ms stall look like a suspicious shortfall and failed the run; the mechanism was fine and
     * the yardstick was wrong. <em>A measurement compared against the wrong baseline fails in the direction of
     * whichever one is wrong, and says nothing about which.</em>
     */
    private double digestCost(GutenbergFixture fx) {
        String projectId = "digest-" + System.nanoTime();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), interval);
        VersionId head = engine.share(projectId, fx.copy(), log).id();
        Project state = engine.resolve(projectId, head);

        long warmUntil = System.nanoTime() + 750_000_000L;
        int warmed = 0;
        while (System.nanoTime() < warmUntil) {
            ProjectDigest.of(state);
            warmed++;
        }
        // A time-based warm-up can still be a cold one when each iteration is slow, and this is exactly where a
        // maximum-based comparison would be poisoned by it. Say so rather than silently reporting a cold number.
        if (warmed < 5) {
            System.out.printf("  (warning: %s warmed only %d digest iterations)%n", fx.label(), warmed);
        }
        int reps = fx.elementCount() > 20_000 ? 3 : 10;
        long t0 = System.nanoTime();
        for (int i = 0; i < reps; i++) {
            ProjectDigest.of(state);
        }
        return ((System.nanoTime() - t0) / 1e6) / reps;
    }

    /** A change package of {@code editsPerCommit} retitles, recorded through the production recorder. */
    private ChangePackage edits(GutenbergFixture fx, int version) {
        Project working = fx.copy();
        ProjectSpace space = new ProjectSpace("edit", working, VersionId.of("v0"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        List<ModelElementId> books = fx.bookIds();
        for (int i = 0; i < editsPerCommit; i++) {
            ModelElementId id = books.get((version * editsPerCommit + i) % books.size());
            space.project().element(id).setAttribute("title", "retitled-" + version + "-" + i);
        }
        List<AbstractOperation> ops = new ArrayList<>(space.pendingOperations());
        return new ChangePackage(ops, log);
    }

    private record Arm(double stallMs, double maxStallMs, int stalledOver5ms, int samples,
                       List<String> digests, long fallbacks) {
    }
}
