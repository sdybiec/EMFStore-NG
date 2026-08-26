package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.realtime.AutoUpdater;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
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
 * {@code getChanges(base, head)} and replays it. That is a replica guarantee, not an approximation: the span is the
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
 * <p><b>Thread-safety, and why the fetch is deliberately outside the lock.</b> The applier runs on the version-event
 * reader thread and on the reconcile timer; application threads read concurrently. {@link Project} implementations
 * are not thread-safe, so both sides go through one {@link ReentrantReadWriteLock} — but the write lock is held
 * <em>only for the replay</em>, never for the two round-trips that fetch the span. That split is the whole reason
 * {@link #pull()} re-implements the no-pending case of {@link SynchronizationController#update()} instead of calling
 * it: {@code update()} fetches and applies as one unit, so any lock wrapped around it is also wrapped around the
 * network. Measured on loopback with an in-memory store, a 4,000-operation change package spent ~32 ms fetching and
 * ~3 ms applying; holding the lock across both stalled every reader for the full ~90 ms of the update. Over a real
 * network against a real datastore the fetch dominates by more, not less.
 *
 * <p>Appliers serialize against each other on a separate {@link ReentrantLock}, so only one fetch is in flight per
 * follower and the base version cannot move between fetch and replay. Readers never wait on that lock — only on the
 * replay itself.
 *
 * <p>The lock is <b>fair</b> on purpose: with an unfair lock a sustained read load can starve the applier, and the
 * replica then falls arbitrarily far behind while every read still "succeeds" — the failure mode this design exists
 * to avoid. Even so, readers do stall for the replay, proportional to the span. A follower that cannot tolerate any
 * stall should apply to a {@link Project#copy()} off-lock and publish it to a volatile field, so readers take no lock
 * at all; that trades one model copy per update (cost proportional to the <em>model</em>) for a stall proportional to
 * the <em>span</em>. See the design note, §"What delays consumers see".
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
    private final ProjectSpace space;
    private final AutoCloseable subscription;
    private final ScheduledExecutorService reconciler;

    // Fair on purpose: a sustained read load must not starve the applier. See the class javadoc.
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    // Serializes appliers against each other (never against readers), so one fetch is in flight at a time and the
    // base version cannot move between fetching a span and replaying it.
    private final ReentrantLock applierLock = new ReentrantLock();

    private final List<Consumer<VersionId>> listeners = new CopyOnWriteArrayList<>();
    private final AtomicLong reads = new AtomicLong();
    private final AtomicLong pushed = new AtomicLong();
    private final AtomicLong reconciles = new AtomicLong();
    private final AtomicLong advanced = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong maxFetchMicros = new AtomicLong();
    private final AtomicLong maxApplyMicros = new AtomicLong();
    private final AtomicLong largestSpanOps = new AtomicLong();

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
        ProjectSpace space = new ProjectSpace(projectId, checkout.project(), checkout.version());
        return new ModelFollower(name, client, projectId, branch, space, reconcileEvery);
    }

    private ModelFollower(String name, RepositoryHttpClient client, String projectId, String branch,
                          ProjectSpace space, Duration reconcileEvery) {
        this.name = Objects.requireNonNull(name, "name");
        this.projectId = projectId;
        this.branch = branch;
        this.client = client;
        this.space = space;
        // No change recorder is installed on the space: nothing records, so pending stays empty and every pull is a
        // fast-forward. That invariant is what makes a follower a follower.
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
        lock.readLock().lock();
        try {
            reads.incrementAndGet();
            return query.apply(space.project());
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * The version this replica currently reflects. Pair it with a read when a consumer needs to know <em>how</em>
     * current an answer is — a follower is eventually consistent by construction, so the honest surface stamps its
     * answers rather than pretending they are live.
     */
    public VersionId version() {
        lock.readLock().lock();
        try {
            return space.baseVersion();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Registers a listener fired (off the read/write lock) whenever the replica advances to a new version. */
    public void addVersionListener(Consumer<VersionId> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Pulls now rather than waiting for the timer or a version event. Returns {@code true} if the replica advanced.
     * Propagates transport failures — {@link #reconcileQuietly()} is the swallowing variant the timer uses.
     */
    public boolean reconcileNow() {
        return pull();
    }

    /** A snapshot of this follower's counters. */
    public Stats stats() {
        return new Stats(reads.get(), pushed.get(), reconciles.get(), advanced.get(), failed.get(),
                maxFetchMicros.get(), maxApplyMicros.get(), largestSpanOps.get());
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
     * {@link SynchronizationController#update()}, split so the two round-trips happen <b>outside</b> the reader lock
     * and only the replay happens inside it — see the class javadoc for why that split is the point of this class.
     *
     * <p>The span is applied <b>as recorded</b>, never canonized. That is not an optimization: the recorded span is
     * the exact sequence the server applied to move {@code base → head}, and canonizing it first can annihilate an
     * index-bearing pair that was not a no-op, silently diverging the replica. {@code SynchronizationController}
     * carries the full reasoning on {@code applyRaw}; the two must not drift apart.
     *
     * @return {@code true} if the replica advanced
     */
    private boolean pull() {
        VersionId head;
        VersionId base;
        List<AbstractOperation> span;
        applierLock.lock();
        try {
            base = version();
            long fetchStart = System.nanoTime();
            head = client.headOf(projectId, branch);            // round-trip 1 — readers unaffected
            if (head.equals(base)) {
                return false;                                    // already at head; the common case for a quiet burst
            }
            span = client.getChanges(projectId, base, head);     // round-trip 2 — readers unaffected, and this is the
                                                                 // expensive half for a large change package
            record(maxFetchMicros, (System.nanoTime() - fetchStart) / 1_000);
            largestSpanOps.accumulateAndGet(span.size(), Math::max);

            long applyStart = System.nanoTime();
            lock.writeLock().lock();                             // readers stall from here...
            try {
                for (AbstractOperation op : span) {
                    op.apply(space.project());
                }
                space.setBaseVersion(head);
            } finally {
                lock.writeLock().unlock();                       // ...to here — proportional to the span, not the fetch
            }
            record(maxApplyMicros, (System.nanoTime() - applyStart) / 1_000);
        } finally {
            applierLock.unlock();
        }
        advanced.incrementAndGet();
        for (Consumer<VersionId> listener : listeners) {         // off both locks: a listener cannot block readers
            listener.accept(head);
        }
        return true;
    }

    private static void record(AtomicLong high, long micros) {
        high.accumulateAndGet(micros, Math::max);
    }

    private static ThreadFactory daemon(String threadName) {
        return runnable -> {
            Thread t = new Thread(runnable, threadName);
            t.setDaemon(true);
            return t;
        };
    }
}
