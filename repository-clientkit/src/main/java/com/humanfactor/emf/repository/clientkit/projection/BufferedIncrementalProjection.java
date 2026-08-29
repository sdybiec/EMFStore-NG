package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

/**
 * Option D+F of {@code docs/published/where-the-cache-goes.html}: <b>two projections maintained incrementally in
 * lockstep, one serving while the other is written.</b> Option D's cheap per-commit update with option F's
 * refusal to make anyone wait for it.
 *
 * <p><b>It copies nothing.</b> The two buffers are materialized independently at cold start and each is then fed
 * every span — "the accumulated result of every span ever applied to it", as the page puts it. That is worth
 * stating because this repository's design note claimed the opposite three times, and used the imagined copy as
 * the reason not to build this. There is no copy step, and the real difficulty is elsewhere (below).
 *
 * <h2>The protocol</h2>
 *
 * <p>Fold the span into the spare, swap, fold the <em>same</em> span into the buffer that just stopped serving.
 * Both stamps stay equal, every buffer sees every span exactly once, and the invariant is "write the spare, never
 * the server". Swap without that discipline and the two drift apart permanently: a buffer stranded at v7 while its
 * partner reaches v8 can never be advanced by the v8→v9 span alone.
 *
 * <h2>The hazard the invariant does not cover</h2>
 *
 * <p>"Write the spare, never the server" is necessary and <b>not sufficient</b>, which is the thing that makes this
 * option more than two of option D and a pointer. The instant the swap happens, the old server <em>becomes</em> the
 * spare — and a reader that picked it up a microsecond earlier is still reading it when the second fold begins. No
 * other option in the family has this: C and F publish immutable finished values, and D mutates a single model
 * under the follower's own write lock.
 *
 * <p>So each buffer carries its own lock. The applier takes a buffer's write lock before folding, which on the
 * retired buffer means <b>waiting for its in-flight readers to drain</b>; readers take the serving buffer's read
 * lock with {@code tryLock} and re-read the pointer if it fails. At most one buffer is ever write-locked, so a
 * reader always finds an unlocked one immediately — that is what makes "readers never block" true here rather
 * than merely intended. The waiting is done by the applier, bounded by the longest read in flight.
 *
 * <p>Consequently {@link #read} is the supported way to read this projection, and — unlike every other option —
 * {@link GuardedReplica#readProjection} is <b>not</b> sufficient. That method holds the <em>replica's</em> read
 * lock, which has nothing to do with these buffers. {@link #projection()} exists to satisfy the seam and is safe
 * only inside {@link #read}.
 *
 * <h2>It cannot coalesce, and that is the ceiling</h2>
 *
 * <p>Ten commits landing while a fold is in flight cost all ten spans, applied twice each. Options C and F would
 * do one derivation covering all ten. The span cannot be canonized first to shorten it — {@code
 * SynchronizationController.applyRaw} documents why — so the work is irreducible, and past a saturation point
 * staleness grows without bound instead of settling at one version. {@link Stats#pending()} is where that shows
 * before it becomes a mystery: a queue depth that trends upward is this option failing, and nothing else reports
 * it. {@code BufferedProjectionCeilingBenchmark} measures where the point is for a given metamodel — around
 * 3,600–4,500 operations per second on a feature map, and 168,000–190,000 on an ordinary one, which is why this
 * option is almost never the answer on a metamodel without feature maps.
 *
 * @param <T> the derived value
 */
public final class BufferedIncrementalProjection<T> implements ProjectionCache<T>, AutoCloseable {

    /** One buffer plus the lock that keeps readers off it while it is being folded. */
    private static final class Slot<T> {
        private final IncrementalProjection<T> projection;
        private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

        Slot(IncrementalProjection<T> projection) {
            this.projection = projection;
        }
    }

    private record Pending(VersionId head, List<AbstractOperation> span) {}

    private final ReadGuard guard;
    private final Slot<T> a;
    private final Slot<T> b;
    private volatile Slot<T> serving;

    private final BlockingQueue<Pending> queue = new LinkedBlockingQueue<>();
    private final Thread applier;
    private volatile boolean running = true;

    /** Signalled when no span is in flight — see {@link #inFlight} for why the queue alone cannot say that. */
    private final Object idle = new Object();

    /**
     * Spans accepted and not yet folded into <b>both</b> buffers.
     *
     * <p>Incremented before the span becomes visible in {@link #queue} and decremented only after
     * {@link #applyInLockstep} returns, so it is never an under-count. The queue on its own cannot answer this:
     * {@code poll()} removes the span before the applier can mark itself busy, and a "queue empty and not folding"
     * test taken in that window reports settled while a span sits dequeued and unfolded. {@link #awaitSettled}
     * returned true there, and its caller then read a projection missing the span it had just supplied.
     */
    private final AtomicInteger inFlight = new AtomicInteger();

    private final AtomicLong swaps = new AtomicLong();
    private final AtomicLong foldsApplied = new AtomicLong();
    private final AtomicLong reads = new AtomicLong();

    /**
     * Materializes <b>two</b> buffers from the replica and starts the applier thread.
     *
     * @param guard   the replica's read guard — both materializations happen inside it
     * @param factory builds one buffer from the replica; called twice. Each buffer is an ordinary
     *                {@link IncrementalProjection}, so this option is literally two of option D in lockstep
     * @param at      the version the replica currently reflects
     */
    public BufferedIncrementalProjection(ReadGuard guard,
                                         Function<Project, ? extends IncrementalProjection<T>> factory,
                                         VersionId at) {
        this.guard = Objects.requireNonNull(guard, "guard");
        Objects.requireNonNull(factory, "factory");
        this.a = new Slot<>(guard.read(replica -> require(factory.apply(replica))));
        this.b = new Slot<>(guard.read(replica -> require(factory.apply(replica))));
        this.serving = a;
        this.applier = new Thread(this::drain, "buffered-incremental-applier");
        this.applier.setDaemon(true);
        this.applier.start();
    }

    private static <T> IncrementalProjection<T> require(IncrementalProjection<T> built) {
        return Objects.requireNonNull(built, "factory returned null");
    }

    /**
     * Runs {@code query} against the serving buffer, holding it still for the duration. <b>This is the supported
     * read path</b>; see the class javadoc on why {@link GuardedReplica#readProjection} is not.
     *
     * <p>Never blocks: at most one buffer is write-locked at a time, so re-reading the pointer after a failed
     * {@code tryLock} always finds one that is free.
     */
    public <R> R read(Function<T, R> query) {
        Objects.requireNonNull(query, "query");
        for (;;) {
            Slot<T> slot = serving;
            if (slot.lock.readLock().tryLock()) {
                try {
                    reads.incrementAndGet();
                    return query.apply(slot.projection.projection());
                } finally {
                    slot.lock.readLock().unlock();
                }
            }
            Thread.onSpinWait(); // the applier is folding this one; the other is serving by now
        }
    }

    /**
     * The serving buffer's value, for the seam. Safe only inside {@link #read} — a bare call can hand back a
     * buffer that the applier begins folding a moment later.
     */
    @Override
    public T projection() {
        return serving.projection.projection();
    }

    /** The version the <em>serving</em> buffer has reached, which lags the replica by up to one span. */
    @Override
    public VersionId version() {
        return serving.projection.version();
    }

    /**
     * Queues the span and returns. Runs under the follower's write lock, so it does no folding at all — moving
     * that work off the lock is the entire difference between this option and option D.
     *
     * <p>Spans are <b>never</b> coalesced or reordered: each buffer must see each span exactly once, in order.
     */
    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        // Count first, publish second: the reverse order reopens the window this counter exists to close.
        inFlight.incrementAndGet();
        queue.add(new Pending(head, List.copyOf(span)));
    }

    /**
     * Re-derives from the replica and compares against the serving buffer — the drift check every stateful option
     * needs, delegated to {@link IncrementalProjection#verify()}. Both buffers accumulate independently, so a fold
     * that is wrong in one is usually wrong in both; this checks the one that is answering.
     */
    @Override
    public Optional<String> verify() {
        Slot<T> checking = serving;
        // Two locks, because this touches two things: the replica, which the guard protects, and the buffer,
        // which its own lock protects. Unlike read(), this one may wait — a sampling check is not on the path
        // that must never block.
        return guard.read(ignored -> {
            checking.lock.readLock().lock();
            try {
                return checking.projection.verify();
            } finally {
                checking.lock.readLock().unlock();
            }
        });
    }

    /** Waits, bounded, until every queued span has been folded into both buffers. */
    public boolean awaitSettled(Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        synchronized (idle) {
            while (inFlight.get() > 0) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    return false;
                }
                idle.wait(Math.max(1, remainingNanos / 1_000_000));
            }
            return true;
        }
    }

    /** Counters. {@link Stats#pending()} is the one to alarm on — see the ceiling note in the class javadoc. */
    public Stats stats() {
        return new Stats(swaps.get(), foldsApplied.get(), reads.get(), inFlight.get());
    }

    /**
     * @param swaps   times the serving buffer changed — one per span applied
     * @param folds   spans folded into a buffer. <b>Twice</b> the number of spans, by construction: that doubling
     *                is what this option pays to keep the work off the lock
     * @param reads   reads served
     * @param pending spans queued and not yet applied to both buffers. Zero in steady state; a number that trends
     *                upward means the commit rate has passed what this option can sustain, and staleness is
     *                growing without bound
     */
    public record Stats(long swaps, long folds, long reads, int pending) {}

    @Override
    public void close() {
        running = false;
        applier.interrupt();
    }

    @Override
    public String toString() {
        return "BufferedIncrementalProjection[serving " + version() + ", " + inFlight.get() + " pending]";
    }

    // ---- the applier ------------------------------------------------------------------------------------------

    private void drain() {
        while (running) {
            Pending next;
            try {
                next = queue.poll(50, TimeUnit.MILLISECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return;
            }
            if (next == null) {
                signalIfIdle();
                continue;
            }
            try {
                applyInLockstep(next);
            } catch (RuntimeException foldFailed) {
                // A fold that throws leaves this buffer behind its partner, which the lockstep invariant cannot
                // repair — the pair is now unusable and verify() is what will say so. Keep the thread alive so the
                // queue does not silently stop draining. The span still stops being in flight: it will not be
                // retried, and leaving it counted would hang every awaitSettled after it.
            } finally {
                inFlight.decrementAndGet();
                signalIfIdle();
            }
        }
    }

    /** Fold the spare, swap, fold the retired one — draining its readers first. */
    private void applyInLockstep(Pending pending) {
        Slot<T> spare = serving == a ? b : a;
        fold(spare, pending);

        Slot<T> retired = serving;
        serving = spare;              // one volatile write; readers move to the freshly folded buffer
        swaps.incrementAndGet();

        // The retired buffer may still have readers on it from before the swap. Its write lock waits for them —
        // the applier waits, never a reader.
        fold(retired, pending);
    }

    private void fold(Slot<T> slot, Pending pending) {
        slot.lock.writeLock().lock();
        try {
            slot.projection.onAdvanced(pending.head(), pending.span());
            foldsApplied.incrementAndGet();
        } finally {
            slot.lock.writeLock().unlock();
        }
    }

    private void signalIfIdle() {
        if (inFlight.get() == 0) {
            synchronized (idle) {
                idle.notifyAll();
            }
        }
    }
}
