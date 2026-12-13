package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.LiveEmfProjection;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.VersionKeyedMemo;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A narrated, headless demonstration of <b>cached projections over a follower</b> — what to do once a replica is
 * local and the application's reads are more expensive than {@code element(id).getAttribute(...)}. The runnable
 * companion to {@code docs/design/projection-cache-reference-implementations.md} and to
 * {@code docs/published/where-the-cache-goes.html}; {@link ReadOnlyFollowerTour} is the tour of the replica this one
 * builds on.
 *
 * <p>Two of the seven caching options from that page are shipped implementations, and this tour runs both against one
 * real server at the same time, registered on one {@link ModelFollower}:
 *
 * <ul>
 *   <li><b>Option B</b> — {@link VersionKeyedMemo}, a memoized aggregate. Neutral, metamodel-free, thirty lines of
 *       mechanism, and the default answer for a query whose cost is O(model) and whose result is small.</li>
 *   <li><b>Option D</b> — {@link LiveEmfProjection}, one typed EMF model kept in step by <em>applying</em> each span
 *       to it. Reads are typed and cost nothing; the price is paid on the write path.</li>
 * </ul>
 *
 * <p><b>What the transcript proves</b>, each assertion enforced by {@code require}:
 *
 * <ol>
 *   <li><b>Registration is atomic against the applier.</b> Both projections go in through
 *       {@link com.humanfactor.emf.repository.clientkit.projection.GuardedReplica#registerNew}, so no commit can
 *       land in the window between materializing a projection and subscribing it.</li>
 *   <li><b>A memo evaluates once per version, not once per read.</b> {@value #READS} reads of an O(model) aggregate
 *       cost exactly one evaluation.</li>
 *   <li><b>Invalidation is lazy and correct.</b> A commit invalidates without recomputing; the next read recomputes
 *       exactly once and returns the new answer. Both halves are pinned, because asserting only one of them would
 *       pass against an implementation that eagerly recomputed on the applier thread.</li>
 *   <li><b>Both projections move in lockstep with the replica.</b> Same version stamp, same commit.</li>
 *   <li><b>Option D stays incremental.</b> Operations applied equals the span size, and the {@code XMIResource} is
 *       the same object it was at cold start — an identity change would mean it had quietly become a rebuild.</li>
 *   <li><b>A stateful projection can drift, silently, and only {@code verify()} notices.</b> A second live projection
 *       is built and never registered — the ordinary mistake — and then serves a wrong answer indefinitely without
 *       throwing or logging.</li>
 *   <li><b>Verification runs off both locks.</b> A reader started from inside a version listener runs to completion
 *       while the sampling verifier is rebuilding the model to check it.</li>
 * </ol>
 *
 * <h2>Why nothing here asserts a time</h2>
 *
 * <p>The design note calls for the projection benchmarks to serve as regression guards, and the honest form of that
 * is <b>counters, not thresholds</b>. The measurements behind
 * {@code docs/published/where-the-cache-goes.html} were taken with per-mode forks and median-of-windows precisely
 * because throughput on a shared machine moves by 80–106% between runs, and because an earlier version of that
 * harness produced a confident 15–25% figure that turned out to be an ordering artifact. A tour that asserted
 * "the memo must be 20× faster" would fail on a loaded CI box and prove nothing on a quiet one.
 *
 * <p>So every guard here is a count that is exact by construction — one evaluation per version, {@code n}
 * operations applied for an {@code n}-operation span, one resource object for the life of the projection. Those are
 * the same claims the benchmarks measure in nanoseconds, in the form that cannot be flaky. The timings are printed
 * for information and asserted on by nothing.
 */
public final class ProjectionTour {

    private static final String PROJECT_ID = "projection-catalog";
    private static final String USER = "catalog-reader";
    private static final String PASSWORD = "pw";
    private static final int BOOKS = 200;

    /** Reads of the memoized aggregate. Large enough that "once per version" is a claim about volume. */
    private static final int READS = 20_000;

    private static final Duration RECONCILE_EVERY = Duration.ofMillis(250);

    private static final ModelElementId FEATURED = SampleCatalog.FEATURED;
    private static final String RETITLED = "The Litigators (second edition)";
    private static final String RETITLED_AGAIN = "The Litigators (third edition)";
    private static final String RETITLED_ONCE_MORE = "The Litigators (fourth edition)";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private long clock = 3_000; // deterministic commit timestamps; never Instant.now()

    public ProjectionTour() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ExtendedLibraryTour.ecoreUri()).get(0);
    }

    public static void main(String[] args) {
        TourResult result = new ProjectionTour().run();
        if (!result.lockstep() || !result.stayedIncremental() || !result.driftDetected()) {
            throw new IllegalStateException("the projection tour did not hold — see the transcript above");
        }
    }

    /**
     * The outcome of a run — enough for a test to assert on without re-reading the transcript.
     *
     * @param modelElements      elements in the replicated model
     * @param memoReads          reads answered by the memo
     * @param memoEvaluations    times the memoized query was actually evaluated — one per version read, no more
     * @param spanOperations     operations in the span that carried the first commit
     * @param operationsApplied  operations the live EMF projection applied across the whole run
     * @param lockstep           both projections carried the replica's version stamp after every commit
     * @param stayedIncremental  the live projection mutated one resource throughout and never rebuilt
     * @param driftDetected      {@code verify()} caught the unregistered projection serving a stale answer
     * @param driftReportedOffLock the sampling verifier reported that drift while a reader ran to completion
     */
    public record TourResult(int modelElements, long memoReads, long memoEvaluations, int spanOperations,
                             long operationsApplied, boolean lockstep, boolean stayedIncremental,
                             boolean driftDetected, boolean driftReportedOffLock) {}

    /** An aggregate over the whole model — the shape of query a memo exists for: O(model) in, small out. */
    record Shelf(int books, long pages, String featured) {}

    /** Runs the full narrated demonstration and returns its outcome. */
    public TourResult run() {
        say("=== Vellum — cached projections over a follower ===");

        PersistenceProvider store = new InMemoryPersistenceProvider();
        SessionManager sessions = new SessionManager(new InMemoryAuthenticationStrategy().addUser(USER, PASSWORD));
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();

        try (SampleServer server = SampleServer.start(store, sessions, acl, 0, USER, PASSWORD)) {
            // ---- Scene 1: one replica, two projections registered on it ------------------------------------------
            RepositoryHttpClient curatorClient = server.login();
            Project seeded = mapper.toProject(SampleCatalog.build(mapper, extlib, BOOKS));
            VersionId shared = curatorClient.share(PROJECT_ID, seeded, log("curator", "seed the catalog"));
            int elements = count(seeded);
            say("1. Curator shared a " + elements + "-element catalog at " + shared);

            try (ModelFollower follower = ModelFollower.attach("catalog-api", server.login(), PROJECT_ID,
                    Branch.DEFAULT, RECONCILE_EVERY)) {

                // registerNew, not build-then-register. The factory runs under the read guard and the projection
                // is subscribed before it is released, so there is no window in which a commit lands unseen — one
                // that did would be applied to neither copy, and the projection would be born stale and stay that
                // way. Phase 4 of the design note had to close that window by hand here; phase 5 moved it into
                // GuardedReplica, where it cannot be forgotten.
                VersionKeyedMemo<Shelf> memo =
                        follower.registerNew(replica -> new VersionKeyedMemo<>(replica, ProjectionTour::shelfOf));
                LiveEmfProjection typed = follower.registerNew(replica ->
                        new LiveEmfProjection(replica, extlib, follower.version(), new EmfModelMapper()));
                XMIResource coldStart = typed.projection();
                say("2. Two projections registered on the follower's guarded replica — a version-keyed memo "
                        + "(option B) and a live EMF model (option D), each built and subscribed in one "
                        + "registerNew call so no commit can slip into the gap");

                // ---- Scene 2: the read burst — an O(model) aggregate, evaluated once ------------------------------
                long memoStart = System.nanoTime();
                Shelf answer = null;
                for (int i = 0; i < READS; i++) {
                    answer = follower.replica().readProjection(memo);
                }
                long memoMillis = (System.nanoTime() - memoStart) / 1_000_000;

                long directStart = System.nanoTime();
                Shelf direct = null;
                for (int i = 0; i < READS; i++) {
                    direct = follower.read(ProjectionTour::shelfOf);
                }
                long directMillis = (System.nanoTime() - directStart) / 1_000_000;

                require(answer != null && answer.equals(direct), "the memo returns what the query returns");
                VersionKeyedMemo.Stats afterBurst = memo.stats();
                require(afterBurst.recomputes() == 1,
                        "an O(model) aggregate read " + READS + " times evaluated exactly once, not "
                                + afterBurst.recomputes());
                require(afterBurst.hits() == READS - 1, "every other read was a hit");
                say("3. " + READS + " reads of a " + elements + "-element aggregate: " + afterBurst.recomputes()
                        + " evaluation, " + afterBurst.hits() + " hits (" + percent(afterBurst.hitRate())
                        + "). " + memoMillis + " ms memoized vs " + directMillis + " ms unmemoized on this machine "
                        + "— the ratio is a measurement, the evaluation count is the guarantee");

                // ---- Scene 3: the typed read, which costs nothing at all -------------------------------------------
                require(SampleCatalog.FEATURED_TITLE.equals(titleIn(follower.replica().readProjection(typed))),
                        "the live EMF projection reads the seeded title, typed");
                String bookType = follower.read(ignored ->
                        typed.projection().getEObject(FEATURED.value()).eClass().getName());
                say("4. The same model read through EMF — " + bookType + ".title = \""
                        + SampleCatalog.FEATURED_TITLE + "\" — with no mapping on the read path at all: option D "
                        + "pays for that once, at cold start, and then on every commit");

                // ---- Scene 4: a commit, and what each projection does about it -------------------------------------
                Curator curator = new Curator(curatorClient);
                VersionId afterFirst = curator.retitle(FEATURED, RETITLED, "second edition");
                await(follower, afterFirst);

                // Under the read guard: the replica stamps its version and then advances its projections, both
                // inside the write lock, so only a reader holding the guard sees them together.
                boolean lockstep = follower.read(ignored ->
                        afterFirst.equals(memo.version()) && afterFirst.equals(typed.version()));
                require(lockstep, "both projections carry the replica's version the moment it advances");
                require(memo.stats().recomputes() == 1,
                        "invalidation is lazy: the applier marked the memo stale without evaluating anything on the "
                                + "applier thread");
                Shelf refreshed = follower.replica().readProjection(memo);
                require(RETITLED.equals(refreshed.featured()), "the next read returns the committed value");
                require(memo.stats().recomputes() == 2, "and cost exactly one more evaluation");

                List<AbstractOperation> span = curatorClient.getChanges(PROJECT_ID, shared, afterFirst);
                require(typed.stats().operationsApplied() == span.size(),
                        "the live projection applied the span (" + typed.stats().operationsApplied() + " of "
                                + span.size() + " operations) rather than rebuilding " + elements + " elements");
                boolean stayedIncremental = coldStart == typed.projection();
                require(stayedIncremental,
                        "and mutated the same resource — a new object would mean it had become option C");
                require(RETITLED.equals(titleIn(follower.replica().readProjection(typed))),
                        "the typed read sees it too");
                say("5. Curator committed " + afterFirst + ". The memo was invalidated without being evaluated and "
                        + "recomputed once on the next read; the EMF projection applied " + span.size()
                        + " operation(s) into the same resource instead of rebuilding " + elements + " elements");

                // ---- Scene 5: both self-checks are quiet while both correspond -------------------------------------
                require(verifyUnderGuard(follower, memo).isEmpty(), "the memo verifies clean");
                require(verifyUnderGuard(follower, typed).isEmpty(), "the live projection verifies clean");
                say("6. Both self-checks quiet: the memo matches a fresh evaluation, and the live model matches a "
                        + "fresh rebuild from the replica");

                // ---- Scene 6: the drift, which is the whole reason verify() exists ----------------------------------
                // The ordinary mistake, made deliberately: a projection is built and never registered. Nothing
                // about this fails. It answers, it answers quickly, and it answers wrongly, forever.
                LiveEmfProjection forgotten = follower.read(replica ->
                        new LiveEmfProjection(replica, extlib, follower.version(), new EmfModelMapper()));
                VersionId afterSecond = curator.retitle(FEATURED, RETITLED_AGAIN, "third edition");
                await(follower, afterSecond);

                require(RETITLED.equals(titleIn(forgotten.projection())),
                        "the unregistered projection is serving the previous version's answer");
                Optional<String> complaint = verifyUnderGuard(follower, forgotten);
                boolean driftDetected = complaint.isPresent() && complaint.get().contains(FEATURED.value());
                require(driftDetected, "and verify() is the only thing that notices: " + complaint);
                require(verifyUnderGuard(follower, typed).isEmpty(),
                        "while the registered projection is still correct");
                say("7. A second live projection was built and never registered. It kept answering \"" + RETITLED
                        + "\" after " + afterSecond + " landed — nothing threw, nothing logged, and the only signal "
                        + "was verify(): " + complaint.orElse("(none)"));

                // ---- Scene 7: the production posture — sample it, off both locks -----------------------------------
                List<String> divergences = new CopyOnWriteArrayList<>();
                List<String> readsDuringVerification = new CopyOnWriteArrayList<>();
                CountDownLatch listenersRan = new CountDownLatch(1);
                follower.addVersionListener(forgotten.samplingVerifier(1, divergences::add));
                follower.addVersionListener(head -> {
                    Thread reader = new Thread(() -> readsDuringVerification.add(
                            follower.read(p -> p.element(FEATURED).getAttribute("title")).toString()));
                    reader.start();
                    join(reader);
                });
                follower.addVersionListener(head -> listenersRan.countDown()); // fired last: both above have run

                VersionId afterThird = curator.retitle(FEATURED, RETITLED_ONCE_MORE, "fourth edition");
                await(follower, afterThird);
                awaitLatch(listenersRan);

                boolean driftReportedOffLock = !divergences.isEmpty() && !readsDuringVerification.isEmpty();
                require(!divergences.isEmpty(), "the sampling verifier reported the drift by itself");
                require(!readsDuringVerification.isEmpty(),
                        "and a reader started while it was rebuilding ran to completion — version listeners fire "
                                + "off both locks, which is what makes periodic verification affordable");
                say("8. Wired as a version listener, the sampler found the same drift on its own — while a reader "
                        + "started from another listener completed and read \"" + readsDuringVerification.get(0)
                        + "\". Verification costs a full rebuild, so it runs where nobody waits on it.");
                say("   Caveat worth knowing: off both locks means the rebuild is not a snapshot. A span landing "
                        + "mid-verification can produce a false report, so treat a sampler's complaint as a reason "
                        + "to investigate and re-check under the read guard — follower.read(ignored -> "
                        + "projection.verify()) — before calling it a defect.");

                // ---- The cost report -------------------------------------------------------------------------------
                ModelFollower.Stats followerStats = follower.stats();
                VersionKeyedMemo.Stats memoStats = memo.stats();
                say("   memo — " + memoStats.hits() + " hits, " + memoStats.recomputes() + " evaluations, "
                        + memoStats.singleFlightWaits() + " single-flight waits ("
                        + percent(memoStats.hitRate()) + " served without touching the model)");
                say("   live EMF — " + typed.stats().operationsApplied() + " operation(s) applied across "
                        + typed.stats().advances() + " advance(s), against a model of " + elements + " elements; "
                        + typed.stats().verifications() + " verification(s)");
                say("   replica — worst fetch " + followerStats.maxFetchMicros() / 1000.0 + " ms (staleness) vs "
                        + "worst replay " + followerStats.maxApplyMicros() / 1000.0 + " ms (the read stall, and the "
                        + "number both projections add to when they advance)");
                say("=== projection tour complete ===");

                return new TourResult(elements, memoStats.hits() + memoStats.recomputes(), memoStats.recomputes(),
                        span.size(), typed.stats().operationsApplied(), lockstep, stayedIncremental, driftDetected,
                        driftReportedOffLock);
            }
        }
    }

    // ---- the query being cached ---------------------------------------------------------------------------------

    /**
     * A pure function of the whole model — every element visited to total the pages. Cheap per element and
     * ruinous per read, which is exactly the profile {@link VersionKeyedMemo} is for.
     */
    private static Shelf shelfOf(Project project) {
        int books = 0;
        long pages = 0;
        for (ModelElementId id : project.elementIds()) {
            Object value = project.element(id).getAttribute("pages");
            if (value != null) { // Library and Writer have no pages; only Books count
                books++;
                pages += Long.parseLong(String.valueOf(value));
            }
        }
        return new Shelf(books, pages, (String) project.element(FEATURED).getAttribute("title"));
    }

    /**
     * Runs a projection's self-check under the read guard, which is what makes the answer definitive: {@code verify()}
     * rebuilds or re-evaluates from the replica, and a span landing halfway through would leave it comparing two
     * different versions. The cost lands on the applier as a little extra staleness, never on readers as a stall.
     */
    private static Optional<String> verifyUnderGuard(ModelFollower follower, ProjectionCache<?> projection) {
        return follower.read(ignored -> projection.verify());
    }

    private static String titleIn(XMIResource resource) {
        EObject book = resource.getEObject(FEATURED.value());
        return (String) book.eGet(book.eClass().getEStructuralFeature("title"));
    }

    // ---- the write side -----------------------------------------------------------------------------------------

    /** An ordinary editing client with a recorder installed — what a follower is not. */
    private final class Curator {
        private final ApiChangeRecorder recorder = new ApiChangeRecorder();
        private final ControllerSyncGateway gateway;

        Curator(RepositoryHttpClient client) {
            CheckoutResult checkout = client.checkout(PROJECT_ID, Branch.DEFAULT);
            ProjectSpace space = new ProjectSpace(PROJECT_ID, checkout.project(), checkout.version());
            this.recorder.install(space);
            this.gateway = new ControllerSyncGateway(client, space);
        }

        VersionId retitle(ModelElementId book, String title, String why) {
            recorder.setAttribute(book, "title", title);
            CommitResult committed = gateway.commit(log("curator", why));
            require(committed.status() == CommitResult.Status.COMMITTED, "the curator's commit landed");
            return committed.newVersion();
        }
    }

    // ---- small helpers ------------------------------------------------------------------------------------------

    /** Waits for the follower to reach {@code target} over its push channel or its reconcile timer. */
    private static void await(ModelFollower follower, VersionId target) {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (!target.equals(follower.version())) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException(follower + " did not reach " + target);
            }
            sleep(20);
        }
    }

    /** Waits for the version listeners to finish; the version stamp lands before they run, so it is not enough. */
    private static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("version listeners did not run");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join(20_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private LogMessage log(String author, String comment) {
        return new LogMessage(author, Instant.ofEpochSecond(clock++), comment);
    }

    private static int count(Project project) {
        int n = 0;
        for (var ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static String percent(double fraction) {
        return Math.round(fraction * 1000) / 10.0 + "%";
    }

    private static void sleep(long millis) {
        try {
            TimeUnit.MILLISECONDS.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("projection tour invariant failed: " + what);
        }
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
