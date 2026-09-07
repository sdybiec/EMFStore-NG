package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A <b>read-only model follower</b>: one process-local, near-realtime replica of a Vellum project that an application
 * reads at memory speed. The runnable companion to {@code docs/design/read-only-model-followers.md}.
 *
 * <p><b>The shape.</b> Check out <em>once</em>, then tail the deltas forever:
 *
 * <pre>{@code
 * try (ModelFollower catalog = ModelFollower.attach("catalog", client, "library", Branch.DEFAULT,
 *                                                   Duration.ofSeconds(30))) {
 *     String title = catalog.read(p -> p.element(bookId).getAttribute("title"));  // no network
 * }
 * }</pre>
 *
 * <p>The checkout is the cold start and happens once per follower. After that, every commit costs this replica exactly
 * the operations of that commit — not a model — because {@code SynchronizationController.update()} pulls
 * {@code update(base)} and replays it. That is a replica guarantee, not an approximation: the span is the
 * exact operation sequence the server applied to move {@code base → head}, so replayed on a copy that is at
 * {@code base} it reproduces {@code head} by construction (see {@code SynchronizationController.applyRaw}). Steady-state
 * cost therefore tracks the project's <em>edit rate</em>, never its size and never the application's read rate.
 *
 * <p><b>Why it can never conflict.</b> A follower installs no change recorder, so its {@link ProjectSpace} has no
 * pending operations — and {@code update()} only runs conflict detection when pending work exists. Every update is a
 * pure fast-forward: {@code UP_TO_DATE} or {@code UPDATED}, never {@code CONFLICT}. This is the whole reason the
 * read-only case is so much simpler than the editing case, and it is worth preserving: recording edits against a
 * follower turns it back into an ordinary editing client.
 *
 * <p><b>Two channels, one of them authoritative.</b> Push (the version-event SSE stream, via {@link SseCommitNotifier})
 * decides <em>latency</em>; the periodic reconcile decides <em>correctness</em>. Version events are best-effort
 * pointers, so a dropped stream, a coalesced burst, or a missed event is a staleness event and never a divergence
 * event — the next update pulls {@code base → head} whatever the gap. Keep the reconcile interval as the staleness
 * bound you are willing to accept if push stops working entirely, and let push do the rest.
 *
 * <p><b>Thread-safety lives in the kit.</b> The applier runs on the version-event reader thread and on the
 * reconcile timer while application threads read concurrently, and {@link Project} implementations are not
 * thread-safe — so this class owns none of that itself. It holds a {@link GuardedReplica}, which owns the fair
 * read/write lock, the applier lock, the version stamp and the projection fan-out, and which guarantees the split
 * that matters: <b>the fetch runs outside the reader lock, and only the replay runs inside it</b>.
 *
 * <p>That discipline used to live here, and got it wrong in its first version — the write lock was held across the
 * two round-trips, and {@code FollowerDelayProbe} measured a ~90 ms reader stall where correct scoping gives
 * 3.7 ms. It was promoted to {@code repository-clientkit} precisely so it has one implementation, one set of
 * tests, and no second copy to get wrong: {@link GuardedReplica#advance(GuardedReplica.SpanFetcher)} takes the
 * fetch as a callback, so there is no way to express the bad version through its API. What is left here is what is
 * genuinely this sample's business — the transport, the push subscription and the reconcile timer.
 *
 * <p>Readers still stall for the replay, proportional to the span. A follower that cannot tolerate any stall should
 * apply to a {@link Project#copy()} off-lock and publish it to a volatile field, so readers take no lock at all;
 * that trades one model copy per update (cost proportional to the <em>model</em>) for a stall proportional to the
 * <em>span</em>. See the design note, §"What delays consumers see".
 *
 * <p>Keep read functions short and self-contained: they run while the write lock is blocked, and a read function that
 * calls back into the follower will deadlock.
 */
public final class ModelFollower implements AutoCloseable {

    /**
     * What this follower has done since it attached. {@code readsServed} is local work; {@code pushedUpdates} and
     * {@code reconciles} are the only operations that touch the network, so the ratio between them is the point of the
     * whole pattern.
     *
     * @param readsServed     read functions run against the local replica (no network)
     * @param pushedUpdates   updates triggered by a version event arriving on the push channel
     * @param reconciles      updates triggered by the periodic safety-net poll
     * @param versionsAdvanced updates that actually moved the replica's base version
     * @param failedSyncs     updates that threw (server down, network blip) — the replica kept its last good version
     * @param maxFetchMicros  worst time spent fetching a span. Readers do not wait on this; it is <em>staleness</em>
     * @param maxApplyMicros  worst time the write lock was held replaying a span — the consumer-visible read
     *                        <em>stall</em>, and the number to watch when change packages get large
     * @param largestSpanOps  operations in the biggest span applied so far
     */
    public record Stats(long readsServed, long pushedUpdates, long reconciles, long versionsAdvanced,
                        long failedSyncs, long maxFetchMicros, long maxApplyMicros, long largestSpanOps) {

        /** Every operation that went to the server — the number that must stay small as reads grow. */
        public long roundTrips() {
            return pushedUpdates + reconciles;
        }
    }

    private final String name;
    private final String projectId;
    private final String branch;
    private final RepositoryHttpClient client;
    private final GuardedReplica replica;
    private final AutoCloseable subscription;
    private final ScheduledExecutorService reconciler;

    private final AtomicLong pushed = new AtomicLong();
    private final AtomicLong reconciles = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    /**
     * Attaches a follower: one checkout, then a live tail. Blocks until the initial checkout completes and the version
     * event stream is connected; throws if either cannot be established (there is no useful degraded mode for a
     * replica that never got its base state).
     *
     * @param name           a label for logs and {@link #toString()}
     * @param client         an authenticated client — the follower needs READ on the project and nothing more
     * @param projectId      the project to replicate
     * @param branch         the branch to follow
     * @param reconcileEvery the safety-net poll interval — the staleness bound if the push channel stops delivering
     */
    public static ModelFollower attach(String name, RepositoryHttpClient client, String projectId, String branch,
                                       Duration reconcileEvery) {
        Objects.requireNonNull(client, "client");
        CheckoutResult checkout = client.checkout(projectId, branch); // the cold start — once per follower
        GuardedReplica replica = new GuardedReplica(checkout.project(), checkout.version());
        return new ModelFollower(name, client, projectId, branch, replica, reconcileEvery);
    }

    private ModelFollower(String name, RepositoryHttpClient client, String projectId, String branch,
                          GuardedReplica replica, Duration reconcileEvery) {
        this.name = Objects.requireNonNull(name, "name");
        this.projectId = projectId;
        this.branch = branch;
        this.client = client;
        this.replica = replica;
        // No change recorder is installed anywhere: nothing records, so there is no pending work and every pull is
        // a fast-forward. That invariant is what makes a follower a follower.
        //
        // The push trigger subscribes to the version-event stream directly rather than through an AutoUpdater.
        // AutoUpdater is the *editing* client's realtime path — admission gates, deferral while the user types,
        // conflict hand-off to a merge UI — none of which a follower can even reach. More importantly, it applies
        // through an UpdateGuard wrapped around the whole of update(), which would put the fetch inside the reader
        // lock. A follower wants strictly less than AutoUpdater offers, and wants it split differently.
        this.subscription = client.subscribeVersionEvents(projectId, this::onVersionEvent);

        long millis = Math.max(1, reconcileEvery.toMillis());
        this.reconciler = Executors.newSingleThreadScheduledExecutor(daemon(name + "-reconcile"));
        this.reconciler.scheduleWithFixedDelay(this::reconcileQuietly, millis, millis, TimeUnit.MILLISECONDS);
    }

    /**
     * Runs {@code query} against the local replica under the read lock and returns its result. No network, no
     * serialization, no allocation beyond whatever the query itself does — this is the call an application makes at
     * volume.
     */
    public <T> T read(Function<Project, T> query) {
        return replica.read(query);
    }

    /**
     * Registers a projection — a memoized query, a typed view — advanced in lockstep with the replica. Read it back
     * through {@link GuardedReplica#readProjection}, not by calling {@code projection()} directly, which would race
     * the applier. See {@code docs/design/projection-cache-reference-implementations.md}.
     */
    public void register(ProjectionCache<?> projection) {
        replica.register(projection);
    }

    /**
     * Builds a projection from the replica and registers it as one step, leaving no window in which a span can
     * land unseen. Prefer this to {@link #register}: see {@link GuardedReplica#registerNew}.
     */
    public <P extends ProjectionCache<?>> P registerNew(Function<Project, P> factory) {
        return replica.registerNew(factory);
    }

    /** The guarded replica itself, for callers that want to read a registered projection under the read lock. */
    public GuardedReplica replica() {
        return replica;
    }

    /**
     * The version this replica currently reflects. Pair it with a read when a consumer needs to know <em>how</em>
     * current an answer is — a follower is eventually consistent by construction, so the honest surface stamps its
     * answers rather than pretending they are live.
     */
    public VersionId version() {
        return replica.version();
    }

    /** Registers a listener fired (off the read/write lock) whenever the replica advances to a new version. */
    public void addVersionListener(Consumer<VersionId> listener) {
        replica.addVersionListener(listener);
    }

    /** A snapshot of this follower's counters. */
    public Stats stats() {
        GuardedReplica.Stats guarded = replica.stats();
        return new Stats(guarded.readsServed(), pushed.get(), reconciles.get(), guarded.advances(), failed.get(),
                guarded.maxFetchMicros(), guarded.maxApplyMicros(), guarded.largestSpanOps());
    }

    @Override
    public void close() {
        reconciler.shutdownNow();
        try {
            subscription.close();
        } catch (Exception ignored) {
            // best-effort unsubscribe
        }
    }

    @Override
    public String toString() {
        return "ModelFollower[" + name + " @ " + version() + "]";
    }

    // ---- the applier side -----------------------------------------------------------------------------------------

    /** A version event arrived on the push channel. Events are pointers, so the pull decides what actually moved. */
    private void onVersionEvent(VersionEvent event) {
        if (!projectId.equals(event.projectId()) || (branch != null && !branch.equals(event.branch()))) {
            return; // not our project, or a branch we do not follow
        }
        pushed.incrementAndGet();
        try {
            pull();
        } catch (RuntimeException unreachable) {
            failed.incrementAndGet(); // the reconcile timer will retry; see reconcileQuietly
        }
    }

    /** The timer's best-effort poll: a failed pull leaves the replica at its last good version and is counted. */
    private void reconcileQuietly() {
        reconciles.incrementAndGet();
        try {
            pull();
        } catch (RuntimeException unreachable) {
            // The server is down, restarting, or unreachable. The replica is stale, not wrong — keep serving reads
            // from the last good version and try again on the next tick. This is the only correct response: a
            // follower that cleared or failed its model on a transport blip would turn a latency event into an outage.
            failed.incrementAndGet();
        }
    }

    /**
     * Fast-forwards the replica to the branch head. This is the no-pending-work case of
     * {@link SynchronizationController#update()}, expressed as a fetch handed to
     * {@link GuardedReplica#advance(GuardedReplica.SpanFetcher)} — which is what puts the two round-trips outside
     * the reader lock and leaves only the replay inside it. {@code update()} fetches and applies as one unit, so
     * any lock wrapped around it wraps the network too; that is why a follower does not call it.
     *
     * <p>The span is applied <b>as recorded</b>, never canonized. That is not an optimization: the recorded span is
     * the exact sequence the server applied to move {@code base → head}, and canonizing it first can annihilate an
     * index-bearing pair that was not a no-op, silently diverging the replica. {@code SynchronizationController}
     * carries the full reasoning on {@code applyRaw}; the two must not drift apart.
     *
     * <p><b>This propagates transport failures</b>; {@link #reconcileQuietly()} is the swallowing variant, and the
     * only one on a timer. Both callers below therefore have to decide what a failed pull means for them, which is
     * why neither shares the other's catch block.
     *
     * @return {@code true} if the replica advanced
     */
    private boolean pull() {
        try {
            return replica.advance(base -> {
                // One round-trip — readers unaffected throughout. This was two, headOf then getChanges, which on a
                // poller mattered twice over: the quiet case (nothing to fetch) still paid a full call before it
                // could learn there was nothing to fetch.
                UpdateSpan span = client.update(projectId, branch, base);
                return span.isUpToDate()
                        ? GuardedReplica.Span.upToDate()              // the common case for a quiet burst
                        : new GuardedReplica.Span(span.head(), span.operations());
            });
        } catch (RuntimeException transportFailure) {
            throw transportFailure;
        } catch (Exception checked) {
            throw new IllegalStateException("pull failed for " + projectId, checked);
        }
    }

    private static ThreadFactory daemon(String threadName) {
        return runnable -> {
            Thread t = new Thread(runnable, threadName);
            t.setDaemon(true);
            return t;
        };
    }
}
