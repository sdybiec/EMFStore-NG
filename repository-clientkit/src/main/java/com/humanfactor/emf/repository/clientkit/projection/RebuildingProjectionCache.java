package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * The simplest possible {@link ProjectionCache}: throw the derived value away when the replica advances, and derive
 * it again on the next read. This is option C — the lazy projection — of
 * {@code docs/published/where-the-cache-goes.html}.
 *
 * <p><b>It is a real cache and it is the oracle, and those are the same property seen twice.</b> It cannot drift,
 * because it holds nothing across an advance that could drift. That makes it useless under a high commit rate —
 * every advance throws the work away — and it makes it the definition of correct: a projection is correct exactly
 * when it equals what this would have produced. {@code ProjectionCacheContract} in the testkit uses it in that
 * second role, comparing every other implementation against it at every version.
 *
 * <p><b>When to use it in production.</b> When the replica advances rarely relative to reads, or when the
 * projection is read rarely relative to advances. In the first case you pay one derivation per version and amortize
 * it across many reads; in the second you skip derivations for versions nobody looked at. The option it loses to is
 * {@link IncrementalProjection} — which folds spans forward and is therefore cheap under a high commit rate, at the
 * price of being able to drift and needing {@code verify()} to notice. Choosing between them is choosing which of
 * those costs you would rather carry, and this one carries no correctness risk at all.
 *
 * <h2>Threading — and why this class single-flights</h2>
 *
 * <p>A follower serves many readers under a <b>shared</b> read lock, so the instant a version lands, every reader
 * in flight misses at once. This class derives <b>once per version</b> however many readers arrive together: the
 * hit path is lock-free (two volatile reads), and the miss path is single-flighted through a monitor so the losers
 * wait and then take the winner's value.
 *
 * <p>That is not a micro-optimization here, and it is the one thing this class got wrong for longer than any other
 * projection in the kit. Option C's derivation is a <em>whole projection</em> — a full EMF materialization is
 * hundreds of milliseconds and a resident model — so eight concurrent readers without this ran eight simultaneous
 * materializations and held eight models, against the one the memory budget on the published page accounts for.
 * {@link Stats#singleFlightWaits()} counts the derivations that saved.
 *
 * <p><b>The caller must still hold the replica's read guard.</b> A derivation reads the replica, and the replica is
 * not thread-safe against a concurrent replay; the guard is what excludes the applier. This class's own
 * synchronization excludes the other <em>readers</em>, which the guard by design does not. Read it through
 * {@link GuardedReplica#readProjection} and both are handled.
 *
 * @param <T> the derived value
 */
public final class RebuildingProjectionCache<T> implements ProjectionCache<T> {

    private final Project replica;
    private final Function<Project, T> deriver;

    private final Object deriveLock = new Object();
    private final AtomicLong derivations = new AtomicLong();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong singleFlightWaits = new AtomicLong();

    /** The latest version the follower has reported. Written by the applier, read by every reader. */
    private volatile VersionId head;

    /** The derived value and the version it came from, replaced as one unit so a reader never tears. */
    private volatile Derived<T> derived;

    /**
     * @param replica the follower's neutral replica; read, never written
     * @param deriver a <b>pure</b> function of the replica — the contract's correctness claim is only as good as
     *                this purity, since a deriver that reads the clock or a counter makes every comparison fail
     */
    public RebuildingProjectionCache(Project replica, Function<Project, T> deriver) {
        this.replica = Objects.requireNonNull(replica, "replica");
        this.deriver = Objects.requireNonNull(deriver, "deriver");
    }

    /**
     * As above, but stamped with the version {@code replica} already reflects — which is the honest answer for a
     * cache built over a replica that is at some version, rather than {@code null} until the first advance. A
     * consumer that pairs a read with {@link #version()} to say how current its answer is needs this one.
     *
     * @param at the version {@code replica} currently reflects, or {@code null} if it has not been advanced
     */
    public RebuildingProjectionCache(Project replica, Function<Project, T> deriver, VersionId at) {
        this(replica, deriver);
        this.head = at;
    }

    /**
     * The derived value as of {@link #version()}, materialized now if the replica has moved since the last read.
     * Concurrent callers at the same version cause <b>one</b> derivation, not one each.
     */
    @Override
    public T projection() {
        Derived<T> current = derived;
        VersionId at = head;
        if (current != null && Objects.equals(current.version(), at)) {
            hits.incrementAndGet();
            return current.value();
        }
        synchronized (deriveLock) {
            // Re-check: while we waited, the reader that won the race may already have derived this version.
            Derived<T> afterWait = derived;
            VersionId stillAt = head;
            if (afterWait != null && Objects.equals(afterWait.version(), stillAt)) {
                singleFlightWaits.incrementAndGet();
                return afterWait.value();
            }
            T value = deriver.apply(replica);
            derived = new Derived<>(stillAt, value);
            derivations.incrementAndGet();
            return value;
        }
    }

    /**
     * The version {@link #projection()} will correspond to — the head the follower last reported. Because a read
     * re-derives whenever the head has moved, what is served always matches this stamp.
     */
    @Override
    public VersionId version() {
        return head;
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        // The span is not read: this implementation rebuilds from the replica, which the follower has already
        // advanced. That is exactly why it cannot diverge, and exactly why it cannot be cheap.
        this.head = head;
    }

    @Override
    public Optional<String> verify() {
        // Nothing is retained across an advance, so there is nothing that could have drifted. Rebuilding here to
        // "prove" it would compare a fresh derivation against a fresh derivation.
        return Optional.empty();
    }

    /** Derivation and hit counts. See {@link Stats}. */
    public Stats stats() {
        return new Stats(hits.get(), derivations.get(), singleFlightWaits.get());
    }

    /**
     * @param hits              reads answered from the cached value without deriving
     * @param derivations       reads that ran the deriver — at most one per version, unless the deriver throws
     * @param singleFlightWaits reads that waited on a concurrent derivation and then used its result. Each one is
     *                          a whole projection the naive implementation would have built in parallel with the
     *                          one it then threw away
     */
    public record Stats(long hits, long derivations, long singleFlightWaits) {

        /** Reads answered without deriving, as a fraction of all reads. NaN before the first read. */
        public double hitRate() {
            long reads = hits + derivations + singleFlightWaits;
            return reads == 0 ? Double.NaN : (double) (hits + singleFlightWaits) / reads;
        }
    }

    private record Derived<T>(VersionId version, T value) {}
}
