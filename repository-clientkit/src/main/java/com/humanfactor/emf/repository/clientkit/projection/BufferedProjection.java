package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Option F of {@code docs/published/where-the-cache-goes.html}: <b>keep serving the previous value while the next
 * one is derived in the background.</b> Option C with the rebuild moved off the reading thread — which converts a
 * latency problem into a staleness problem, the trade a follower already makes everywhere else.
 *
 * <p>It is <b>not</b> a copy of anything. Each refresh is a fresh derivation from the replica, exactly as option C
 * does it, so nothing is retained across a version that could drift. What is held twice is the <em>value</em>: the
 * one being served and the one being built.
 *
 * <h2>The refresh policy is the design surface, so it is a parameter</h2>
 *
 * <p>The staleness bound debounces on the <b>version advance</b>, not on a clock. An advance arms a rebuild for
 * {@code staleness} from now; further advances inside that window fold into the same rebuild rather than extending
 * it; one rebuild fires when the deadline expires. Ten commits in a burst therefore cost one derivation, and an
 * idle projection derives <em>never</em> — which a periodic timer cannot express. {@link Stats#coalesced()} counts
 * the advances that folded in, which is the number that says whether the bound is doing anything.
 *
 * <p>A refresh that finishes to find the replica has moved again re-arms itself, so a sustained commit rate
 * degrades to back-to-back derivations rather than to unbounded staleness — the ceiling being "one derivation per
 * {@code staleness}", which is a ceiling you can live with. That is the property option D+F does not have.
 *
 * <h2>version() reports what is published, not what the replica reached</h2>
 *
 * <p>This is the whole of F's honesty. {@link #projection()} corresponds to {@link #version()}, which lags the
 * replica by up to one refresh. A consumer that needs to know how current an answer is reads the stamp; a consumer
 * that needs the newest answer wants option C or D instead. Because every published value is a complete derivation
 * taken under the guard, what is served is always a faithful materialization of a real version — stale, never
 * incoherent.
 *
 * <h2>Threading, and the one place the "never blocks" claim needs a caveat</h2>
 *
 * <p>{@link #onAdvanced} runs on the applier under the write lock and does nothing but stamp a version and arm a
 * timer — it must never derive, or F would be option C with extra steps. The derivation happens on the scheduler
 * thread, inside {@link ReadGuard#read}, which is why the guard is a constructor parameter rather than something
 * a caller may forget: a derivation racing the applier reads a half-applied model.
 *
 * <p><b>The caveat.</b> {@link GuardedReplica}'s lock is <em>fair</em>, deliberately, so that a sustained read load
 * cannot starve the applier. A consequence follows that F's usual description does not mention: while a long
 * derivation holds the read lock, an applier waiting for the write lock is queued ahead of readers that arrive
 * afterwards, so those readers wait for the derivation too. "Reads never block" is therefore exact when the
 * derivation is short relative to the read rate, and approximate when it is not. If a derivation is long enough
 * for that to matter — a full EMF materialization of a large feature-map model is hundreds of milliseconds — hand
 * this class a guard that copies first and derives outside the lock:
 *
 * <pre>{@code
 * ReadGuard snapshotting = new ReadGuard() {
 *     public <T> T read(Function<Project, T> query) {
 *         Project snapshot = guarded.read(Project::copy);   // brief: a neutral copy, not a materialization
 *         return query.apply(snapshot);                     // the expensive part, off the lock entirely
 *     }
 * };
 * }</pre>
 *
 * <p>That trades one neutral copy per refresh for a reader stall bounded by the copy rather than by the
 * derivation. It is a decision about your model size and read rate, which is why it is a guard you supply rather
 * than a mode this class picks.
 *
 * @param <T> the derived value
 */
public final class BufferedProjection<T> implements ProjectionCache<T>, AutoCloseable {

    /** A derived value and the replica version it was derived from, replaced as one unit so a reader never tears. */
    private record Published<T>(T value, VersionId version) {}

    private final ReadGuard guard;
    private final Function<Project, T> deriver;
    private final long stalenessMillis;
    private final ScheduledExecutorService scheduler;
    private final boolean ownsScheduler;

    /** Guards the arm/disarm bookkeeping only; never held across a derivation. */
    private final Object arm = new Object();
    private boolean armed;

    /**
     * The latest version the applier has reported. Written under the write lock (inside {@link #onAdvanced}) and
     * read inside the guard, so a refresh reads it with the applier excluded and captures it exactly.
     */
    private volatile VersionId pending;

    private volatile Published<T> current;

    private final AtomicLong refreshes = new AtomicLong();
    private final AtomicLong coalesced = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    /**
     * Derives once, synchronously, so {@link #projection()} is answerable immediately, and owns a daemon scheduler
     * that {@link #close()} shuts down.
     *
     * @param guard     the replica's read guard — {@link GuardedReplica} is one
     * @param deriver   a <b>pure</b> function of the replica
     * @param staleness how long an advance may wait before a rebuild fires. {@code ZERO} refreshes as soon as the
     *                  scheduler can run, which is the setting for a test rather than for production
     * @param at        the version the replica currently reflects
     */
    public BufferedProjection(ReadGuard guard, Function<Project, T> deriver, Duration staleness, VersionId at) {
        this(guard, deriver, staleness, at, null);
    }

    /**
     * As above, but refreshing on {@code scheduler}, which the caller owns and {@link #close()} leaves running.
     * Use this to share one thread across several projections.
     */
    public BufferedProjection(ReadGuard guard, Function<Project, T> deriver, Duration staleness, VersionId at,
                              ScheduledExecutorService scheduler) {
        this.guard = Objects.requireNonNull(guard, "guard");
        this.deriver = Objects.requireNonNull(deriver, "deriver");
        this.stalenessMillis = Math.max(0, Objects.requireNonNull(staleness, "staleness").toMillis());
        this.ownsScheduler = scheduler == null;
        this.scheduler = scheduler != null ? scheduler : Executors.newSingleThreadScheduledExecutor(daemon());
        this.pending = at;
        this.current = new Published<>(guard.read(deriver), at);
    }

    /** The most recently published value. Never blocks on a refresh, and never null. */
    @Override
    public T projection() {
        return current.value();
    }

    /** The version {@link #projection()} corresponds to — <b>not</b> the version the replica has reached. */
    @Override
    public VersionId version() {
        return current.version();
    }

    /**
     * Stamps the new version and arms a rebuild if one is not already pending. Runs under the follower's write
     * lock, so it does no work beyond that — which is the entire point of this option.
     */
    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        // The span is not read: this option re-derives from the replica, which the follower has already advanced.
        synchronized (arm) {
            pending = head;
            if (armed) {
                coalesced.incrementAndGet(); // folded into the rebuild already scheduled
                return;
            }
            armed = true;
            schedule();
        }
    }

    /** Always empty: every published value is a complete derivation, so there is no accumulated state to drift. */
    @Override
    public Optional<String> verify() {
        return Optional.empty();
    }

    /**
     * Derives now on the calling thread and publishes the result, bypassing the staleness bound. For a caller that
     * has just committed and wants its own write reflected before it reads — and for tests, which should not sleep.
     *
     * <p>Unlike the background refresh, a failure here <b>propagates</b>: the caller asked for this derivation, so
     * the caller is told. The last published value is left intact either way.
     */
    public void refreshNow() {
        publish();
        synchronized (arm) {
            if (Objects.equals(pending, current.version())) {
                armed = false;
                arm.notifyAll();
            }
        }
    }

    /**
     * Waits until no rebuild is pending, so a caller can assert on a settled projection rather than poll one.
     *
     * @return {@code false} if it was still refreshing when {@code timeout} expired
     */
    public boolean awaitSettled(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (arm) {
            while (armed) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    return false;
                }
                arm.wait(Math.max(1, remainingNanos / 1_000_000));
            }
            return true;
        }
    }

    /** Counters. {@link Stats#coalesced()} says whether the staleness bound is earning its keep;
     *  {@link Stats#failed()} is the one to alarm on. */
    public Stats stats() {
        return new Stats(refreshes.get(), coalesced.get(), failed.get());
    }

    /**
     * @param refreshes derivations that published a value — compare against the number of advances
     * @param coalesced advances that folded into a rebuild already armed, and so cost nothing
     * @param failed    derivations that threw. <b>Alarm on this.</b> A failing deriver is retried at the staleness
     *                  cadence and goes on serving its last good value, so nothing else about the projection looks
     *                  wrong — it just stops moving, and only this counter says why
     */
    public record Stats(long refreshes, long coalesced, long failed) {}

    /** Shuts down the scheduler if this projection created it; leaves a caller-supplied one running. */
    @Override
    public void close() {
        if (ownsScheduler) {
            scheduler.shutdownNow();
        }
    }

    @Override
    public String toString() {
        return "BufferedProjection[serving " + version() + ", replica at " + pending + "]";
    }

    // ---- the refresh cycle ------------------------------------------------------------------------------------

    private void schedule() {
        try {
            scheduler.schedule(this::refresh, stalenessMillis, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException closed) {
            armed = false; // already holding `arm`; a closed projection simply stops refreshing
            arm.notifyAll();
        }
    }

    private void refresh() {
        try {
            publish();
        } catch (RuntimeException derivationFailed) {
            // Keep serving the last good value, count the failure, and let the re-arm below try again on the next
            // tick. A failed derivation is staleness, not an outage — the same response the follower makes to a
            // failed fetch, and for the same reason. The retry cadence is the staleness bound, which is one more
            // reason not to run a production projection at ZERO.
            failed.incrementAndGet();
        }
        synchronized (arm) {
            if (Objects.equals(pending, current.version())) {
                armed = false;
                arm.notifyAll();
            } else {
                schedule(); // the replica moved while we derived, so go again rather than sit stale
            }
        }
    }

    /**
     * One derivation, under the guard. {@code pending} is read <em>inside</em> the guard on purpose: the applier
     * sets it under the write lock, so reading it here — with the applier excluded — stamps the value with exactly
     * the version it was derived from, rather than with whatever was current before the lock was taken.
     */
    private void publish() {
        current = guard.read(model -> new Published<>(deriver.apply(model), pending));
        refreshes.incrementAndGet();
    }

    private static ThreadFactory daemon() {
        return runnable -> {
            Thread t = new Thread(runnable, "buffered-projection-refresh");
            t.setDaemon(true);
            return t;
        };
    }
}
