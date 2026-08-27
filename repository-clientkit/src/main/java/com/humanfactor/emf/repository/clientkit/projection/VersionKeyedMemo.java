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
 * Option B of {@code docs/published/where-the-cache-goes.html}: memoize the answer to one query and throw it away
 * when the replica advances. The place to start when reads outgrow a plain walk of the replica, because
 * <b>invalidation is free</b> — versions are immutable and a follower's stamp is monotone, so "is this stale?" is
 * one reference comparison and never a question about which parts of the model changed.
 *
 * <p><b>One memo is one query.</b> An application with five hot queries holds five of these over the same replica
 * and advances them together; that is deliberate, and the reason {@link ProjectionCache} is not a map. Each query
 * then invalidates, recomputes and reports hit rates on its own, which is what you want the first time one of the
 * five turns out to be the expensive one.
 *
 * <h2>What this adds over recomputing by hand</h2>
 *
 * <p>The mechanism — recompute when the version moves — is the same one option C uses for a whole typed
 * projection, and writing it badly is easy in exactly two ways, both of which this class exists to close:
 *
 * <ul>
 *   <li><b>Concurrent readers must not all recompute.</b> A follower serves many readers under a shared read lock,
 *       so the instant a version lands, every reader in flight sees a stale memo at once. The naive version
 *       recomputes once per reader. This one recomputes <b>once per version</b> however many readers arrive
 *       together — the hit path is lock-free, and the miss path is single-flighted through a monitor so the
 *       losers wait and then take the winner's value rather than duplicating its work.
 *       {@link Stats#singleFlightWaits()} counts how often that saved a recompute.</li>
 *   <li><b>You cannot tune what you cannot see.</b> The advice attached to this option is "start here and
 *       measure"; a memo with no hit rate is not measurable. {@link #stats()} reports hits, recomputes and
 *       single-flight waits.</li>
 * </ul>
 *
 * <h2>Threading</h2>
 *
 * <p>This class is safe for concurrent {@link #projection()} calls and takes no lock of the follower's — so it can
 * be called from inside the follower's read guard without any risk of inversion. <b>The caller must still hold
 * that read guard</b>: a recompute reads the replica, and the replica is not thread-safe against a concurrent
 * replay. {@link #onAdvanced} is expected on the applier thread, under the write guard, and is deliberately trivial
 * so it adds nothing to the reader stall — it records the new version and returns; the recompute happens later, on
 * whichever reader asks first.
 *
 * @param <T> the query result
 */
public final class VersionKeyedMemo<T> implements ProjectionCache<T> {

    private final Project replica;
    private final Function<Project, T> query;

    private final Object recomputeLock = new Object();
    private final AtomicLong hits = new AtomicLong();
    private final AtomicLong recomputes = new AtomicLong();
    private final AtomicLong singleFlightWaits = new AtomicLong();

    /** The latest version the follower has reported. Written by the applier, read by every reader. */
    private volatile VersionId head;

    /** The memoized answer and the version it was computed at, replaced as one unit so a reader never tears. */
    private volatile Memoized<T> memoized;

    /**
     * @param replica the follower's neutral replica; read, never written
     * @param query   a <b>pure</b> function of the replica. It is called under the caller's read guard and may be
     *                called on any reader thread, so it must not mutate the replica, block on the applier, or
     *                depend on anything but the model.
     */
    public VersionKeyedMemo(Project replica, Function<Project, T> query) {
        this.replica = Objects.requireNonNull(replica, "replica");
        this.query = Objects.requireNonNull(query, "query");
    }

    @Override
    public T projection() {
        Memoized<T> current = memoized;
        VersionId at = head;
        if (current != null && Objects.equals(current.version, at)) {
            hits.incrementAndGet();
            return current.value;
        }
        synchronized (recomputeLock) {
            // Re-check: while we waited, the reader that won the race may already have computed this version.
            Memoized<T> afterWait = memoized;
            VersionId stillAt = head;
            if (afterWait != null && Objects.equals(afterWait.version, stillAt)) {
                singleFlightWaits.incrementAndGet();
                return afterWait.value;
            }
            T value = query.apply(replica);
            memoized = new Memoized<>(stillAt, value);
            recomputes.incrementAndGet();
            return value;
        }
    }

    @Override
    public VersionId version() {
        return head;
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        // The span is not read. Invalidation here is "the version moved", which is why this option is cheap
        // enough to be the default and why it costs nothing on the applier thread.
        this.head = head;
    }

    /**
     * Recomputes and compares against what is memoized. Unlike a cache that retains nothing between reads, this
     * one holds a value across reads, so the check has real content: it catches an invalidation bug — a stale
     * answer served after the replica moved — which is the only way a memo can be wrong.
     *
     * <p>Costs a full recompute, and does not replace the memoized value. Sample it; do not call it per read.
     */
    @Override
    public Optional<String> verify() {
        Memoized<T> current = memoized;
        if (current == null) {
            return Optional.empty(); // nothing memoized yet, so nothing can be stale
        }
        VersionId at = head;
        if (!Objects.equals(current.version, at)) {
            // Known stale and correctly marked so: the next read recomputes. Not a divergence.
            return Optional.empty();
        }
        T fresh = query.apply(replica);
        return Objects.equals(fresh, current.value)
                ? Optional.empty()
                : Optional.of("memo at " + at + " does not match a fresh evaluation of the query");
    }

    /** Hit rate and recompute counts. See {@link Stats}. */
    public Stats stats() {
        return new Stats(hits.get(), recomputes.get(), singleFlightWaits.get());
    }

    /**
     * @param hits              reads answered from the memo without recomputing
     * @param recomputes        reads that evaluated the query — at most one per version, unless the query throws
     * @param singleFlightWaits reads that waited on a concurrent recompute and then used its result; each one is a
     *                          recompute the naive implementation would have performed
     */
    public record Stats(long hits, long recomputes, long singleFlightWaits) {

        /** Reads answered without evaluating the query, as a fraction of all reads. NaN before the first read. */
        public double hitRate() {
            long reads = hits + recomputes + singleFlightWaits;
            return reads == 0 ? Double.NaN : (double) (hits + singleFlightWaits) / reads;
        }
    }

    private record Memoized<T>(VersionId version, T value) {}
}
