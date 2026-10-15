package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.drift.Sha256;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.validation.CommitValidator;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>What option A would actually cost on the commit path</b> — the benchmark
 * {@code docs/design/detecting-model-drift.md} §6 called for and then argued around for want of.
 *
 * <p>That note declines option A — a state digest on <em>every</em> version, rather than only where a snapshot
 * lands — "until a measurement shows the commit-path cost is negligible against the per-project ceiling. That is
 * a benchmark, not an argument." This is the benchmark. It exists to make the decision a reading rather than a
 * position.
 *
 * <p><b>The question is a ratio, not a duration.</b> A digest takes however long it takes; what decides option A
 * is how that compares with what the commit critical section <em>already</em> spends — and <b>what it already
 * spends now depends on whether the project is governed</b>.
 *
 * <h2>The premise this was written on, and what replaced it — read this before the ratios</h2>
 *
 * <p>This benchmark was written when {@code RepositoryService.commit} did the following before appending
 * anything, on every commit of every project:
 *
 * <pre>
 *   Project base = engine.resolve(projectId, expectedBase);   // full state materialised
 *   validator.validate(base, cp);                              // the reason it is materialised
 * </pre>
 *
 * <p>from which this javadoc concluded that the expensive half of a digest — having the whole model in hand —
 * was <em>already paid on every commit</em>. <b>That is no longer true, and for an ungoverned project it is the
 * opposite of true.</b> §14.1's structural validator now reads the one thing it ever wanted from a base state —
 * which ids are in it — from {@code VersioningEngine.elementIdsAt}'s index rather than from a materialised
 * project, and the resolve that used to stand above it is now conditional:
 *
 * <pre>
 *   validator.validate(engine.elementIdsAt(projectId, expectedBase), cp);   // no state at all
 *   if (schema.isPresent()) {                          // governed only
 *       Project base = engine.resolve(projectId, expectedBase);
 *       cp.apply(base);                                // in place; kept as `resulting`
 *       enforceConformance(schema.get(), resulting, ...);
 *   }
 *   prepared = resulting == null
 *           ? engine.prepareSnapshotResolving(...)     // resolves ONLY when a snapshot is due
 *           : engine.prepareSnapshotOf(..., resulting);
 * </pre>
 *
 * <p>So the premise splits, and the two halves pull opposite ways:
 *
 * <ul>
 *   <li><b>Governed</b> — the conclusion holds, and more strongly than when it was written. The resolve happens
 *       on every commit, the apply is now in place rather than a copy, and the prepare takes that same object,
 *       so the state option A would digest is already in hand and already advanced: option A adds the canonical
 *       form and the hash, and nothing else.</li>
 *   <li><b>Ungoverned</b> — the conclusion is <b>wrong</b>. Such a commit materialises the project only when a
 *       snapshot is due, which at this benchmark's defaults is 4 commits in 120.
 *       {@code ResolvesPerCommitBenchmarkTest} measures it directly: over 30 commits at interval 25 an
 *       ungoverned run resolves <b>twice in all</b> — once for the one snapshot that falls due and once for
 *       {@code elementIdsAt} filling its id index — against <b>31</b> for the governed arm. On the other 26, option A would have to add <b>the resolve as well</b>
 *       — the largest single term in the table below — to a commit that no longer pays it. For that arm the
 *       {@code resolve} column is not an already-paid cost; it is part of option A's price.</li>
 * </ul>
 *
 * <p>The six timed columns are produced by the run that prints them, so those were never stale. The two
 * <em>percentages</em> beside each row were, because they are arithmetic over those columns and the arithmetic
 * encoded the old premise: the ungoverned increment left out the resolve it must now pay, and the governed
 * denominator left out the resolve it does pay — which overstated that arm by about 2x on the largest model.
 * Both are corrected in {@link #measure}, where the expressions that were there are recorded beside the ones
 * that replaced them. <b>This is the dangerous kind of rot: a measurement whose premise has moved still prints,
 * still passes its own guards, and still reads as a result.</b>
 *
 * <p>The phases below are measured separately because whether each one is already paid depends on the project:
 *
 * <ul>
 *   <li><b>apply</b> ({@code base.copy()} then apply the package). Already paid for a governed project, where
 *       {@code enforceConformance} must have the resulting state in order to validate it; not paid for an
 *       ungoverned one, so option A's increment differs between the two and both are reported. <b>This column
 *       is an upper bound on that term</b>: it includes a copy that neither path now makes — the governed path
 *       applies in place because the base is not read again, and {@code prepareSnapshotResolving} applies in
 *       place onto a state it resolved for itself.</li>
 *   <li><b>canonical form</b> and <b>hash</b>, reported separately rather than as one digest number, because the
 *       claim that the canonical form dominates is a claim and this is where it gets checked. The canonical form
 *       is split again — wire encode versus serialising it to text — because only the first is intrinsic to a
 *       digest; a string that is hashed once and discarded is an implementation choice, and a benchmark that
 *       reports one number cannot tell you which of the two you are paying for.</li>
 *   <li><b>the hash a server could use instead.</b> {@code Sha256} is portable because J2CL does not emulate
 *       {@code MessageDigest} and the browser tier needs it; option A is server-side, and the server does not.
 *       Timed rather than assumed, because "it would be faster over there" is the kind of claim that gets
 *       repeated into a decision without anyone timing it.</li>
 * </ul>
 *
 * <p><b>Anti-vacuity.</b> A benchmark that measures the easy case reports a flattering ratio and looks exactly
 * like one that measured the real thing. Four guards, all asserted rather than printed:
 *
 * <ul>
 *   <li>The measured head must <b>not</b> be a snapshot version. If it were, the {@code resolve} column would be
 *       a snapshot read with zero replay rather than what a resolve costs mid-interval, which is the figure every
 *       row here is read against. The guard still bites for the reason it always did; only its old rationale
 *       moved with the premise above, since a mid-interval resolve is now a cost option A would <em>add</em> on
 *       an ungoverned project rather than one the commit path already pays.</li>
 *   <li>The phases must <b>reconstruct the production digest</b>. Timing them separately means this no longer
 *       measures {@code ProjectDigest.of}; it measures a reassembly of it, and a reassembly that drifted would
 *       report the cost of a computation the product does not perform.</li>
 *   <li>The JDK hash must <b>equal</b> the portable one, or the speedup reported for it is the cost of computing
 *       something else — which is not a speedup.</li>
 *   <li>Hash throughput must not vary more than 2× across models. Same code, different amounts of data: a spread
 *       means the rows are not comparable and every ratio in them is an artifact. This one earns its place —
 *       written first at 4×, it passed while the cold row it exists to catch sat in the output at 2.7×. <b>A bound
 *       chosen after seeing the number is a bound chosen to accommodate it.</b></li>
 *   <li>Every phase must have done work: a non-empty canonical form, a digest carrying the {@code sha256:}
 *       prefix, and a resolved project with the fixture's element count.</li>
 * </ul>
 *
 * <p><b>Warm-up is by elapsed time, not iteration count</b>, and that is not a detail. A fixed count warms the
 * smallest model for about forty milliseconds — enough to run it, nowhere near enough for C2 to compile and for
 * the compiled code to be what runs — and the first row then reported its hash at a third of the throughput the
 * largest model measured: the same code over less data, apparently slower. It also made the canonical form look
 * superlinear, which sent two readings of {@code ProjectDigest} looking for a quadratic term that is not there.
 * <b>An artifact of a cold measurement is indistinguishable from a property of the code, and reads like the more
 * interesting finding.</b>
 *
 * <p>Opt-in: {@code mvn -q -pl repository-integration-tests test -Dtest=CommitPathDigestBenchmarkTest
 * -Dvellum.bench=true} ({@code -Dvellum.bench.large=true} adds the real dataset). Tunables:
 * {@code -Dvellum.bench.versions} (120), {@code -Dvellum.bench.snapshotInterval} (25),
 * {@code -Dvellum.bench.editsPerCommit} (8).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class CommitPathDigestBenchmarkTest {

    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int versions = Integer.getInteger("vellum.bench.versions", 120);
    private final int interval = Integer.getInteger("vellum.bench.snapshotInterval", 25);
    private final int editsPerCommit = Integer.getInteger("vellum.bench.editsPerCommit", 8);

    /** Warm-up budget per model — enough wall time for C2 to compile and for the compiled code to be what runs. */
    private static final long WARM_UP_NANOS = 750_000_000L;

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "digest");

    @Test
    void whatOptionAWouldCostOnTheCommitPath() throws Exception {
        System.out.printf("%n==== option A: digest cost against the commit critical section ====%n");
        System.out.printf("     %d versions, snapshot interval %d, %d edits per commit%n%n",
                versions, interval, editsPerCommit);
        System.out.printf("  %-26s %8s %8s %8s %8s %8s %8s%n",
                "model", "resolve", "validate", "apply", "canonical", "hash", "commit");

        List<Double> hashThroughput = new ArrayList<>();
        for (int books : new int[] {200, 1_000, 5_000}) {
            hashThroughput.add(measure(GutenbergFixture.small(books)));
        }
        if (includeLarge) {
            hashThroughput.add(measure(GutenbergFixture.real()));
        } else {
            System.out.printf("%n  (real dataset skipped — add -Dvellum.bench.large=true)%n");
        }

        // The same hash over more or less data should run at roughly the same throughput. When it does not, the
        // rows are not comparable and the ratio each one reports is an artifact — the way an under-warmed first
        // row once reported the hash at a quarter of the speed the largest model measured. Asserted rather than
        // printed, because a benchmark that quietly reports incomparable rows is worse than one that fails.
        double fastest = hashThroughput.stream().mapToDouble(Double::doubleValue).max().orElseThrow();
        double slowest = hashThroughput.stream().mapToDouble(Double::doubleValue).min().orElseThrow();
        assertTrue(fastest / slowest < 2.0,
                "hash throughput varies " + String.format("%.1f", fastest / slowest) + "x across models ("
                        + hashThroughput + " MB/s) — the same code over different amounts of data should not, so "
                        + "these rows are not comparable. Usually an under-warmed first model; raise the warm-up.");

        System.out.printf("%n  governed   = a project with a conformance validator: the resulting state is already%n");
        System.out.printf("               materialised by enforceConformance, so option A adds only canonical+hash.%n");
        System.out.printf("  ungoverned = no conformance validator, so the commit materialises the project only%n");
        System.out.printf("               where a snapshot is due (%d of %d at interval %d). On the rest, option A%n",
                versions / interval, versions, interval);
        System.out.printf("               adds resolve+apply+canonical+hash -- the resolve column is NOT already%n");
        System.out.printf("               paid for this arm. See the class javadoc: the premise changed under this%n");
        System.out.printf("               benchmark after it was written.%n");
        System.out.printf("  commit     = the whole RepositoryService.commit critical section -- validate from the%n");
        System.out.printf("               id index, prepare (resolving only where a snapshot is due) and append --%n");
        System.out.printf("               over an in-memory provider, on an ungoverned project. A durable%n");
        System.out.printf("               provider only makes this denominator larger, so every percentage above%n");
        System.out.printf("               is an upper bound on what option A would cost a real deployment.%n");
    }

    /**
     * <b>Three routes to a digest on every version, priced against each other.</b>
     *
     * <p>Option A is not the only way to get one. {@code SnapshotPolicy.intervalFor} is contractually {@code >= 1},
     * and the engine snapshots when {@code seq % intervalFor(projectId) == 0} — so <b>interval 1 snapshots every
     * version, and every snapshot already carries a digest</b>. That reaches option A's coverage through an
     * existing per-project dial, with no new field, no FORMAT_4 and no migration. The design note evaluated A as a
     * schema change and never noticed option B's own dial already arrives at the same place.
     *
     * <p>Reaching the same place is not the same as costing the same, and the difference runs the opposite way to
     * the intuition. At interval 1 the commit path pays a <em>full snapshot on every commit</em>: the state is
     * materialised, canonicalised and hashed every time, and the whole model is stored on every version where
     * option A would store 71 bytes.
     *
     * <p><b>It used to cost one resolve more than that, and no longer does.</b> This paragraph said that
     * {@code VersioningEngine.append} materialised the snapshot independently — {@code resolve(base)} then apply
     * — so the resolve the critical section had already done for validation was performed a second time rather
     * than shared. Both halves of that have since moved. The snapshot is now captured <em>before</em> the write
     * lock and handed to {@code append}, which re-materialises only on the counted fallback where a prepared
     * value does not fit ({@code preparedSnapshotFallbacks}); and this arm runs on an ungoverned project, whose
     * critical section no longer resolves for validation at all. So at interval 1 there is exactly one resolve
     * per commit and nothing for it to be shared with.
     *
     * <p><b>And the margin moved the opposite way to the one that reasoning predicts</b>, which is why it was
     * re-run rather than adjusted on paper. Losing the double resolve should make interval 1 relatively
     * cheaper; measured, interval 1 went from <b>1.18x</b> option A on the real dataset to <b>2.15x</b>. The
     * same change that removed the second resolve also removed the <em>unconditional</em> one from the
     * {@code commit@25} column — this arm is ungoverned, so at interval 25 it now resolves on 5 versions in 121
     * instead of all of them — and that shrank option A's own baseline by more than it shrank interval 1's.
     * The finding's direction is unchanged and its margin is roughly doubled. <b>A ratio has two ends, and an
     * improvement at the end you were not looking at moves it the other way.</b>
     *
     * <p>One term does move the other way: at interval 1 the base is always a snapshot, so {@code resolve} never
     * replays. That makes the digest's <em>share</em> of the commit look better while the commit itself gets
     * slower — a case where the ratio improving and the system degrading are the same event, which is exactly why
     * this reports absolute milliseconds beside the ratio.
     *
     * <p><b>Anti-vacuity.</b> Two arms that turned out to be the same configuration would report a difference of
     * zero and look like a finding. So the arms are asserted to differ, and each is asserted to be what it claims:
     * at interval 1 every version carries a snapshot <em>and</em> a digest; at the spaced interval strictly fewer
     * do; and in both, the digest count equals the snapshot count — which is option B's actual claim, checked here
     * rather than believed.
     */
    @Test
    void whatEveryVersionCoverageCostsThreeWays() throws Exception {
        System.out.printf("%n==== a digest on every version: option A versus snapshot interval 1 ====%n");
        System.out.printf("     %d versions, %d edits per commit; mean ms per commit over the warm half%n%n",
                versions, editsPerCommit);
        System.out.printf("  %-26s %12s %12s %9s %12s%n",
                "model", "commit@" + interval, "commit@1", "digest", "A = @" + interval + "+digest");

        List<GutenbergFixture> models = new ArrayList<>();
        for (int books : new int[] {200, 1_000, 5_000}) {
            models.add(GutenbergFixture.small(books));
        }
        if (includeLarge) {
            models.add(GutenbergFixture.real());
        }

        for (GutenbergFixture fx : models) {
            History spaced = buildHistory(fx, interval);
            History every = buildHistory(fx, 1);

            // Each arm must be the configuration it is named after, or the comparison is between two of the same
            // thing wearing different labels — which reports a difference of zero and reads like a result.
            assertEquals(every.versions, every.snapshots,
                    "interval 1 did not snapshot every version (" + every.snapshots + " of " + every.versions
                            + "), so this arm is not the configuration it claims to measure");
            assertTrue(spaced.snapshots < every.snapshots,
                    "both arms snapshotted the same number of versions (" + spaced.snapshots + "), so they are the "
                            + "same configuration and the comparison below is empty");
            // Option B's claim, checked rather than believed: the digest lands exactly where a snapshot lands.
            assertEquals(spaced.snapshots, spaced.digests,
                    "at interval " + interval + ", " + spaced.snapshots + " versions carry a snapshot but "
                            + spaced.digests + " carry a digest — option B says those are the same set");
            assertEquals(every.snapshots, every.digests,
                    "at interval 1, " + every.snapshots + " versions carry a snapshot but " + every.digests
                            + " carry a digest — option B says those are the same set");

            double digestMs = timeDigest(spaced, fx);
            double optionA = spaced.meanCommitMs + digestMs;

            System.out.printf("  %-26s %11.3f %11.3f %8.3f %11.3f%n",
                    fx.label() + " (" + fx.elementCount() + " el)",
                    spaced.meanCommitMs, every.meanCommitMs, digestMs, optionA);
            System.out.printf("  %-26s coverage: %d/%d versions digested at interval %d, %d/%d at interval 1; "
                            + "interval 1 is %.2fx option A%n",
                    "", spaced.digests, spaced.versions, interval, every.digests, every.versions,
                    every.meanCommitMs / optionA);
        }

        System.out.printf("%n  Both right-hand columns buy the same thing — a digest on every version. The%n");
        System.out.printf("  difference is that option A stores 71 bytes per version and interval 1 stores the%n");
        System.out.printf("  whole model, having materialised, canonicalised and hashed it on every commit.%n");
    }

    /** One built history, plus what it actually stored — the counts the guards check the arms against. */
    private record History(String projectId, VersioningEngine engine, VersionId head,
                           double meanCommitMs, int versions, int snapshots, int digests) {
    }

    private History buildHistory(GutenbergFixture fx, int snapshotInterval) {
        String projectId = "cov-" + fx.label().replaceAll("\\W+", "-") + "-i" + snapshotInterval + "-"
                + System.nanoTime();
        InMemoryPersistenceProvider provider = new InMemoryPersistenceProvider();
        VersioningEngine engine = new VersioningEngine(provider, snapshotInterval);
        RepositoryService service = new RepositoryService(engine);
        VersionId head = engine.share(projectId, fx.copy(), log).id();

        double commitMs = 0;
        int timed = 0;
        for (int v = 0; v < versions; v++) {
            ChangePackage cp = edits(fx, v);
            long c0 = System.nanoTime();
            head = service.commit(projectId, Branch.DEFAULT, head, cp, log, null, null).id();
            long c1 = System.nanoTime();
            if (v >= versions / 2) { // the warm half; at a spaced interval this is where snapshots amortise
                commitMs += (c1 - c0) / 1e6;
                timed++;
            }
        }

        int snapshots = 0;
        int digests = 0;
        for (Version v : provider.versions(projectId)) {
            if (v.hasSnapshot()) {
                snapshots++;
            }
            if (v.stateDigest() != null && v.stateDigest().startsWith(ProjectDigest.PREFIX)) {
                digests++;
            }
        }
        return new History(projectId, engine, head, commitMs / timed,
                provider.versionCount(projectId), snapshots, digests);
    }

    /** The digest of the head state — what option A would add to a commit that does not already snapshot. */
    private double timeDigest(History history, GutenbergFixture fx) {
        Project head = history.engine().resolve(history.projectId(), history.head());
        assertEquals(fx.elementCount(), count(head),
                "the digest was timed over a different model than the row reports");

        long warmUntil = System.nanoTime() + WARM_UP_NANOS;
        int warmed = 0;
        while (System.nanoTime() < warmUntil || warmed < 25) {
            ProjectDigest.of(head);
            warmed++;
        }

        int reps = fx.elementCount() > 20_000 ? 5 : 25;
        long t0 = System.nanoTime();
        for (int i = 0; i < reps; i++) {
            ProjectDigest.of(head);
        }
        return ((System.nanoTime() - t0) / 1e6) / reps;
    }

    /** Measures one model, prints its row, and returns the hash throughput in MB/s for the comparability guard. */
    private double measure(GutenbergFixture fx) {
        String projectId = "bench-" + fx.label().replaceAll("\\W+", "-") + "-" + System.nanoTime();
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider(), interval);
        RepositoryService service = new RepositoryService(engine);
        VersionId head = engine.share(projectId, fx.copy(), log).id();

        // Build a history so `resolve` has a realistic replay depth rather than landing on a snapshot. The commits
        // go through `RepositoryService`, not `VersioningEngine`, and the difference is the whole denominator:
        // `engine.commit` only appends, while the service's optimistic overload is the actual critical section —
        // it runs the structural validator from the engine's id index, resolves the base where the project is
        // governed, prepares a snapshot (resolving only where one is due), and only then appends. Measuring
        // against the engine call would compare a digest with a list append and report a number several times
        // too large.
        List<ChangePackage> packages = new ArrayList<>();
        double commitMs = 0;
        int commitsTimed = 0;
        for (int v = 0; v < versions; v++) {
            ChangePackage cp = edits(fx, v);
            packages.add(cp);
            long c0 = System.nanoTime();
            head = service.commit(projectId, Branch.DEFAULT, head, cp, log, null, null).id();
            long c1 = System.nanoTime();
            if (v >= versions / 2) { // the warm half — the first commits pay JIT the later ones do not
                commitMs += (c1 - c0) / 1e6;
                commitsTimed++;
            }
        }
        commitMs /= commitsTimed;

        // The guard that makes the ratio mean anything: the measured head must be mid-interval, so `resolve`
        // pays a real replay. A head that happens to be a snapshot makes the already-paid cost look small.
        //
        // Interval 1 is exempt, and the exemption is the point rather than a loophole. This guard exists to catch a
        // head that landed on a snapshot *by luck* at some spaced interval, where the sample would misrepresent the
        // configuration it claims to measure. At interval 1 every version is a snapshot, so a snapshot head is not
        // a sampling accident — it is the steady state, and refusing to measure it would refuse the one
        // configuration that reaches option A's coverage through an existing dial.
        assertTrue(interval == 1 || versions % interval != 0,
                "the measured head is a snapshot version (versions=" + versions + " interval=" + interval
                        + "), so resolve would be a snapshot read with no replay — that understates what the commit "
                        + "path already pays and overstates the digest's share. Choose versions not divisible by "
                        + "the interval.");

        CommitValidator validator = new CommitValidator();
        ChangePackage next = packages.get(packages.size() - 1);
        int reps = fx.elementCount() > 50_000 ? 5 : 25;

        // Warm up every phase together, so none of them is measured against a cold JIT the others escaped.
        //
        // Warmed by elapsed time, not by iteration count, and that distinction is the whole fix. A count warms the
        // small model for about forty milliseconds — long enough to run, nowhere near long enough for C2 to compile
        // and for the compiled code to be what runs — so the first row reported the hash at a third of the
        // throughput the largest model measured: the same code over less data, apparently slower. Raising the count
        // did not help, because the problem was never the count. The smaller the model, the more iterations it
        // takes to warm, which is exactly what a fixed count cannot express.
        long warmUntil = System.nanoTime() + WARM_UP_NANOS;
        int warmed = 0;
        while (System.nanoTime() < warmUntil || warmed < 25) {
            Project warm = engine.resolve(projectId, head);
            validator.validate(warm, next);
            Project applied = applied(warm, next);
            ProjectDigest.of(applied);
            warmed++;
        }

        double resolveMs = 0;
        double validateMs = 0;
        double applyMs = 0;
        double encodeMs = 0;
        double canonicalMs = 0;
        double hashMs = 0;
        String digest = null;
        String canonical = null;
        int resolvedElements = 0;

        for (int i = 0; i < reps; i++) {
            long t0 = System.nanoTime();
            Project base = engine.resolve(projectId, head);
            long t1 = System.nanoTime();
            validator.validate(base, next);
            long t2 = System.nanoTime();
            Project resulting = applied(base, next);
            long t3 = System.nanoTime();
            // The wire encode on its own. A digest cannot avoid this term — it is the model in a canonical
            // representation, which is what a digest *is*. Whatever is left of the canonical form after it is
            // serialisation, and serialisation is avoidable: a streaming writer could feed the hash directly
            // instead of materialising a multi-megabyte String. Measured so that choice is a reading.
            Object encoded = WireCodec.encodeProject(resulting);
            long t4 = System.nanoTime();
            canonical = ProjectDigest.canonicalForm(resulting);
            long t5 = System.nanoTime();
            // The hash on the text the canonical form just produced. Timed directly rather than as
            // `of(...) - canonicalForm(...)`: that subtraction is a difference of two large, separately noisy
            // measurements, and it moved the hash's share from 15% to 29% between two runs of this same
            // benchmark for no reason but noise. A term that swings by 2x is not a term anyone can decide on.
            String hashed = Sha256.ofUtf8(canonical);
            long t6 = System.nanoTime();
            assertTrue(encoded != null, "the wire encode returned nothing");

            // Timing the phases separately means the benchmark is no longer measuring `ProjectDigest.of` — it is
            // measuring a reassembly of it, and a reassembly that drifted would report the cost of something the
            // product does not do. So on the first rep, check the pieces add up to the real thing. Untimed:
            // establishing what was measured is not part of what was measured.
            if (digest == null) {
                digest = ProjectDigest.of(resulting);
                assertEquals(digest, ProjectDigest.PREFIX + hashed,
                        "the phases do not reconstruct the production digest, so the split below describes a "
                                + "computation that is not the one being costed");
                assertEquals(hashed, jdkSha256(canonical),
                        "the JDK hash disagrees with the portable one, so the speedup reported below is the cost "
                                + "of computing something else — which is not a speedup");
            }

            resolveMs += (t1 - t0) / 1e6;
            validateMs += (t2 - t1) / 1e6;
            applyMs += (t3 - t2) / 1e6;
            encodeMs += (t4 - t3) / 1e6;
            canonicalMs += (t5 - t4) / 1e6;
            // `of` recomputes the canonical form, so the hash term is the difference rather than the whole call.
            hashMs += (t6 - t5) / 1e6;
            resolvedElements = base.elementIds().iterator().hasNext() ? count(base) : 0;
        }

        resolveMs /= reps;
        validateMs /= reps;
        applyMs /= reps;
        encodeMs /= reps;
        canonicalMs /= reps;
        hashMs = Math.max(0, hashMs / reps);

        // Every phase did work — a zero here would make the ratio meaningless in the flattering direction.
        assertTrue(canonical != null && !canonical.isEmpty(), "the canonical form was empty");
        assertTrue(digest != null && digest.startsWith(ProjectDigest.PREFIX), "no digest was produced: " + digest);
        assertTrue(resolvedElements == fx.elementCount(),
                "resolve returned " + resolvedElements + " elements, expected " + fx.elementCount()
                        + " — the benchmark measured a different model than it reports");

        double digestOnly = canonicalMs + hashMs;

        // What option A adds, against what that project's commit already costs. The two rows differ in both
        // terms, not just the numerator, which is the whole reason there are two of them.
        //
        // THIS ARITHMETIC WAS WRONG, and it was wrong because the commit path moved under it rather than because
        // anyone mis-derived it. It read `(digestOnly + applyMs) / commitMs` for ungoverned and
        // `digestOnly / (commitMs + applyMs)` for governed, both of which assume that every commit resolves the
        // base — true when this was written, and no longer true for an ungoverned project (see the class
        // javadoc). So:
        //
        //   ungoverned, which is the project measured here, resolves only where a snapshot is due — 4 commits in
        //       120 at the default interval. On the other 116, option A must resolve the base and apply the
        //       package before it has anything to digest, so `resolveMs` belongs in the numerator. Leaving it
        //       out understated this increment.
        //   governed resolves on EVERY commit, so a governed commit's denominator is the measured one plus the
        //       resolve AND the apply that such a commit also pays. Leaving the resolve out of it understated
        //       the denominator, which overstated this arm's percentage — by about 2x on the largest model.
        //
        // The governed denominator double counts a little, and it is stated rather than corrected for: `commitMs`
        // is an ungoverned commit, which does pay a resolve on the 2 of its 60 timed commits where a snapshot
        // falls due. That is ~3% of the resolve term, and it biases the governed figure in the conservative
        // direction — too high, never too low — so correcting it could only make option A look better.
        double ungovernedPct = 100.0 * (digestOnly + resolveMs + applyMs) / commitMs;
        double governedPct = 100.0 * digestOnly / (commitMs + resolveMs + applyMs);

        System.out.printf("  %-26s %8.3f %8.3f %8.3f %8.3f %8.3f %8.3f%n",
                fx.label() + " (" + fx.elementCount() + " el)",
                resolveMs, validateMs, applyMs, canonicalMs, hashMs, commitMs);
        System.out.printf("  %-26s option A adds %+.0f%% governed, %+.0f%% ungoverned; canonical form %,d chars%n",
                "", governedPct, ungovernedPct, canonical.length());
        // What the hash would cost if it did not have to be portable. `Sha256` exists because J2CL does not emulate
        // MessageDigest, and the browser genuinely needs it — but option A is a server-side feature, and the server
        // has MessageDigest. Measured rather than assumed, because "the hash could be faster over there" is the
        // kind of claim that gets repeated into a design decision without anyone ever timing it.
        double jdkHashMs = 0;
        for (int i = 0; i < reps; i++) {
            long h0 = System.nanoTime();
            jdkSha256(canonical);
            jdkHashMs += (System.nanoTime() - h0) / 1e6;
        }
        jdkHashMs /= reps;

        double hashMbPerSec = (canonical.length() / 1_048_576.0) / (hashMs / 1_000.0);
        System.out.printf("  %-26s of that: wire encode %.0f%%, serialise %.0f%%, hash %.0f%% (%.0f MB/s)%n",
                "", 100.0 * encodeMs / digestOnly,
                100.0 * Math.max(0, canonicalMs - encodeMs) / digestOnly,
                100.0 * hashMs / digestOnly, hashMbPerSec);
        System.out.printf("  %-26s if not portable: JDK MessageDigest hashes the same text in %.3f ms (%.1fx), "
                        + "taking the digest to %.1f ms%n",
                "", jdkHashMs, hashMs / Math.max(jdkHashMs, 1e-9), canonicalMs + jdkHashMs);
        return hashMbPerSec;
    }

    private ChangePackage edits(GutenbergFixture fx, int seed) {
        // The recorder mutates a scratch working copy and logs the operations into the space it is installed on;
        // only the operations are wanted here, so the scratch copy is discarded with the space.
        ProjectSpace space = new ProjectSpace("bench", fx.copy(), VersionId.of("base"));
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        fx.applyEdits(recorder, editsPerCommit, seed);
        return new ChangePackage(new ArrayList<>(space.pendingOperations()), log);
    }

    private static Project applied(Project base, ChangePackage cp) {
        Project resulting = base.copy();
        for (AbstractOperation op : cp.operations()) {
            op.apply(resulting);
        }
        return resulting;
    }

    /** The same SHA-256 the portable {@code Sha256} computes, via the JDK — the server-only alternative. */
    private static String jdkSha256(String text) {
        try {
            byte[] out = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(out.length * 2);
            for (byte b : out) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not optional in a JDK", e);
        }
    }

    private static int count(Project p) {
        int n = 0;
        for (var ignored : p.elementIds()) {
            n++;
        }
        return n;
    }
}
