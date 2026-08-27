package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A follower's neutral replica, plus the locking discipline that makes it safe to read while it is being advanced,
 * plus the projections derived from it. Promoted out of the {@code ModelFollower} sample so kit-level projections
 * can build on it ({@code docs/design/projection-cache-reference-implementations.md}, phase 3 prerequisite).
 *
 * <p><b>What this owns is the ordering, not the transport.</b> Fetching a span differs per client — HTTP, Hessian,
 * an in-process endpoint, a test double — so {@link #advance(SpanFetcher)} takes the fetch as a callback. What it
 * guarantees is the part that is easy to get wrong and expensive to get wrong silently:
 *
 * <ol>
 *   <li>The <b>applier lock</b> is held across the whole advance, so only one fetch is in flight and the base
 *       version cannot move between fetching a span and replaying it. Readers never wait on this lock.</li>
 *   <li>Your {@link SpanFetcher} runs with <b>no reader lock held</b>. Whatever it does — two round-trips, a slow
 *       datastore, a retry — costs staleness, and no reader waits on it.</li>
 *   <li>The <b>write lock</b> is taken only for the replay, and released as soon as the replica and its
 *       projections are consistent again.</li>
 * </ol>
 *
 * <p><b>Why that split is the whole point.</b> The first version of this discipline, in the sample it came from,
 * held the write lock across the fetch as well. Measured on loopback against an in-memory store, a 4,000-operation
 * change package spent ~32 ms fetching and ~3 ms applying, and every reader stalled for the full ~90 ms of the
 * update rather than the 3.7 ms of the replay. Over a real network the fetch dominates by more, not less. The
 * shape of this class exists so that mistake cannot be made by accident: there is no method that lets you hold the
 * reader lock across a fetch.
 *
 * <p><b>Projections advance inside the write lock; listeners fire outside it.</b> Registered
 * {@link ProjectionCache}s are notified while the write lock is still held, so a reader sees the replica and every
 * projection at the same version — never a projection one version behind the model it was derived from. The
 * consequence is that {@code onAdvanced} is on the reader-stall path, and <b>a projection that does real work
 * there extends the stall</b>. That constraint is exactly what pushes an implementation from "apply the span to
 * the live projection" to "do the work on a background thread and swap under the lock" — options D and F of
 * {@code docs/published/where-the-cache-goes.html}, and the reason the difference between them is about latency
 * rather than total CPU.
 *
 * <p>Version listeners, by contrast, fire off both locks: they are for waking other work, and a slow listener must
 * not be able to stall readers.
 *
 * <p><b>The lock is fair on purpose.</b> With an unfair lock a sustained read load can starve the applier, and the
 * replica then falls arbitrarily far behind while every read still "succeeds" — a silent staleness failure, which
 * is worse than a visible slow one.
 *
 * <p>Keep read functions short and self-contained. They run while the write lock is blocked, and a read function
 * that calls back into this object to advance it will deadlock.
 */
public final class GuardedReplica implements ReadGuard {

    /**
     * Fetches the operations that move the replica from {@code base} to the current head. Runs <b>outside</b> the
     * reader lock and inside the applier lock — so it may block on the network for as long as it needs without
     * stalling a single reader, and it will not race another advance.
     */
    @FunctionalInterface
    public interface SpanFetcher {
        /**
         * @param base the version the replica is at now
         * @return the span to replay, or {@link Span#upToDate()} if the replica is already at head
         * @throws Exception transport failures propagate to the caller of {@link #advance(SpanFetcher)}; the
         *                   replica keeps its last good version
         */
        Span fetch(VersionId base) throws Exception;
    }

    /**
     * A span and the version it lands on. The operations are applied <b>as recorded</b> and must not be canonized
     * first — {@code SynchronizationController.applyRaw} documents why: canonizing can annihilate an index-bearing
     * pair that was not a no-op, and silently diverge the replica.
     */
    public record Span(VersionId head, List<AbstractOperation> operations) {

        public Span {
            operations = operations == null ? List.of() : List.copyOf(operations);
        }

        /** The replica is already at head; nothing to replay. */
        public static Span upToDate() {
            return new Span(null, List.of());
        }

        boolean isUpToDate() {
            return head == null;
        }
    }

    /**
     * @param readsServed     read functions run against the local replica — local work, no network
     * @param advances        advances that actually moved the version
     * @param maxFetchMicros  worst time inside a {@link SpanFetcher}. Readers do <em>not</em> wait on this; it is
     *                        staleness
     * @param maxApplyMicros  worst time the write lock was held — the consumer-visible read <b>stall</b>, and the
     *                        number that catches a discipline regression
     * @param largestSpanOps  operations in the biggest span applied so far
     */
    public record Stats(long readsServed, long advances, long maxFetchMicros, long maxApplyMicros,
                        long largestSpanOps) {}

    private final Project replica;

    // Fair on purpose: a sustained read load must not starve the applier. See the class javadoc.
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    // Serializes appliers against each other, never against readers.
    private final ReentrantLock applierLock = new ReentrantLock();

    private final List<ProjectionCache<?>> projections = new CopyOnWriteArrayList<>();
    private final List<Consumer<VersionId>> listeners = new CopyOnWriteArrayList<>();

    private final AtomicLong reads = new AtomicLong();
    private final AtomicLong advances = new AtomicLong();
    private final AtomicLong maxFetchMicros = new AtomicLong();
    private final AtomicLong maxApplyMicros = new AtomicLong();
    private final AtomicLong largestSpanOps = new AtomicLong();

    private volatile VersionId version;

    /**
     * @param replica the model to guard. This object takes ownership: nothing else may read or write it except
     *                through {@link #read} and {@link #advance}, or the discipline is void
     * @param at      the version {@code replica} currently reflects
     */
    public GuardedReplica(Project replica, VersionId at) {
        this.replica = Objects.requireNonNull(replica, "replica");
        this.version = at;
    }

    /** Runs {@code query} against the replica under the read lock. No network; this is the call made at volume. */
    @Override
    public <T> T read(Function<Project, T> query) {
        Objects.requireNonNull(query, "query");
        lock.readLock().lock();
        try {
            reads.incrementAndGet();
            return query.apply(replica);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Reads a projection under the same read lock the replica uses, because a projection that recomputes on read
     * touches the replica while doing so. Calling {@code projection()} directly is a race against the applier.
     *
     * <p><b>Be precise about what this excludes.</b> The read lock is <em>shared</em>: it keeps the applier out,
     * and it deliberately does not keep other readers out. A projection that mutates its own state on read — every
     * derive-on-read option does — therefore needs internal synchronization of its own, which
     * {@link VersionKeyedMemo} and {@link RebuildingProjectionCache} both have and which an implementation you
     * write does not get for free from this method.
     *
     * <p>{@link BufferedIncrementalProjection} is the one shipped option this method is <b>not</b> sufficient for
     * at all: its two buffers carry their own locks and this one says nothing about them. Read that option through
     * its own {@code read(...)}.
     */
    public <T> T readProjection(ProjectionCache<T> projection) {
        Objects.requireNonNull(projection, "projection");
        lock.readLock().lock();
        try {
            reads.incrementAndGet();
            return projection.projection();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** The version the replica currently reflects; pair it with a read to stamp how current an answer is. */
    public VersionId version() {
        return version;
    }

    /**
     * Registers a projection to be advanced with the replica. Notified under the write lock, so keep
     * {@link ProjectionCache#onAdvanced} short — see the class javadoc.
     *
     * <p>Prefer {@link #registerNew} when the projection is being built from this replica: building and
     * registering as two calls leaves a window in which a span can land, and a projection that misses a span is
     * born stale and stays that way.
     */
    public void register(ProjectionCache<?> projection) {
        projections.add(Objects.requireNonNull(projection, "projection"));
    }

    /**
     * Builds a projection from the replica and registers it as one indivisible step, so no span can land in
     * between. Returns what the factory built.
     *
     * <pre>{@code
     * LiveEmfProjection typed = guarded.registerNew(replica ->
     *         new LiveEmfProjection(replica, metamodel, guarded.version()));
     * }</pre>
     *
     * <p><b>Why this is not the same as calling {@link #register} afterwards.</b> A projection materializes from
     * the replica at some version, and is then told about every span after it. Do those in two calls and a commit
     * arriving in the gap is applied to neither: the replica moves, the projection's snapshot does not, and
     * {@code onAdvanced} is never called for the span that would have reconciled them. Nothing throws; the
     * projection simply answers one version behind, for the life of the process, until a {@code verify()} sample
     * notices. That is the same silent-drift failure the stateful options are dangerous for, arriving before the
     * projection has served a single read.
     *
     * <p>The factory runs under the <b>read</b> lock, which excludes the applier's replay without excluding other
     * readers. Materializing a large projection therefore costs the applier a little staleness and costs readers
     * nothing — the right way round. Keep the factory to building: it must not advance this replica, which would
     * deadlock.
     *
     * @param factory builds the projection from the replica, which is at {@link #version()} for the duration
     * @return the projection the factory returned, already registered
     */
    public <P extends ProjectionCache<?>> P registerNew(Function<Project, P> factory) {
        Objects.requireNonNull(factory, "factory");
        lock.readLock().lock();
        try {
            P projection = Objects.requireNonNull(factory.apply(replica), "factory returned null");
            projections.add(projection);
            return projection;
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Registers a listener fired off both locks whenever the replica advances. */
    public void addVersionListener(Consumer<VersionId> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * Fetches a span and replays it, with the fetch outside the reader lock and the replay inside it.
     *
     * @return {@code true} if the replica advanced
     * @throws Exception whatever the fetcher threw; the replica keeps its last good version and stays readable
     */
    public boolean advance(SpanFetcher fetcher) throws Exception {
        Objects.requireNonNull(fetcher, "fetcher");
        VersionId head;
        applierLock.lock();
        try {
            long fetchStart = System.nanoTime();
            Span span = fetcher.fetch(version);          // no reader lock held: this may block as long as it likes
            record(maxFetchMicros, (System.nanoTime() - fetchStart) / 1_000);
            if (span == null || span.isUpToDate()) {
                return false;
            }
            head = span.head();
            largestSpanOps.accumulateAndGet(span.operations().size(), Math::max);
            replay(span);
        } finally {
            applierLock.unlock();
        }
        advances.incrementAndGet();
        for (Consumer<VersionId> listener : listeners) { // off both locks: a listener cannot stall readers
            listener.accept(head);
        }
        return true;
    }

    /**
     * Replays a span the caller already holds — for a transport that delivers operations with the notification, or
     * for a test. Prefer {@link #advance(SpanFetcher)} whenever a fetch is involved, so the fetch lands outside the
     * reader lock by construction rather than by the caller remembering to put it there.
     */
    public boolean advance(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        applierLock.lock();
        try {
            largestSpanOps.accumulateAndGet(span.size(), Math::max);
            replay(new Span(head, span));
        } finally {
            applierLock.unlock();
        }
        advances.incrementAndGet();
        for (Consumer<VersionId> listener : listeners) {
            listener.accept(head);
        }
        return true;
    }

    /** A snapshot of the counters. {@code maxApplyMicros} is the one that catches a discipline regression. */
    public Stats stats() {
        return new Stats(reads.get(), advances.get(), maxFetchMicros.get(), maxApplyMicros.get(),
                largestSpanOps.get());
    }

    @Override
    public String toString() {
        return "GuardedReplica[@" + version + ", " + projections.size() + " projection(s)]";
    }

    /** The only place the model is mutated: write lock, replay, stamp, advance projections, release. */
    private void replay(Span span) {
        long applyStart = System.nanoTime();
        lock.writeLock().lock();                          // readers stall from here...
        try {
            for (AbstractOperation op : span.operations()) {
                op.apply(replica);
            }
            this.version = span.head();
            // Inside the lock on purpose: a reader must never see a projection at a different version from the
            // replica it was derived from.
            for (ProjectionCache<?> projection : projections) {
                projection.onAdvanced(span.head(), span.operations());
            }
        } finally {
            lock.writeLock().unlock();                    // ...to here — proportional to the span, not the fetch
        }
        record(maxApplyMicros, (System.nanoTime() - applyStart) / 1_000);
    }

    private static void record(AtomicLong high, long micros) {
        high.accumulateAndGet(micros, Math::max);
    }
}
