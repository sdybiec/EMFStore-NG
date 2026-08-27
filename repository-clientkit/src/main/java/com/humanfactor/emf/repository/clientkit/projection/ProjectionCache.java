package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Optional;

/**
 * Something derived from a follower's neutral replica and kept in step as that replica advances — a memoized query
 * result, a derived index, a typed EMF projection. See
 * {@code docs/design/projection-cache-reference-implementations.md} for why this seam exists and
 * {@code docs/published/where-the-cache-goes.html} for the options it is meant to carry.
 *
 * <p><b>The whole contract is one sentence.</b> {@link #projection()} must return what deriving from the replica
 * at {@link #version()} would return. How an implementation gets there — rebuilding, memoizing, applying the span
 * incrementally, swapping buffers — is its own business, and is exactly the axis the caching options differ on.
 *
 * <p><b>Why one seam covers both families.</b> A version-keyed memo and a live typed projection look like different
 * things, and the design note lists "is this one interface or two?" as an open question. It is one: both are a
 * value derived from (replica, version), and both are wrong in the same way — by not corresponding to the replica.
 * A memo over several queries is several caches, one per query, rather than a reason to widen the interface.
 *
 * <h2>The lifecycle</h2>
 *
 * <ol>
 *   <li>The follower replays a span into the replica, advancing it to {@code head}.</li>
 *   <li>The follower calls {@link #onAdvanced}. <b>The replica is already at {@code head}</b> when this runs, so an
 *       implementation that rebuilds may read it immediately, and one that applies the span incrementally must not
 *       apply it to the replica again.</li>
 *   <li>Readers call {@link #projection()}.</li>
 * </ol>
 *
 * <p><b>Threading is the caller's problem, and it is not a small one.</b> A {@code Project} is not thread-safe, so
 * a follower serving concurrent readers must separate the applier from the readers — and must scope the write lock
 * to the replay, not to the fetch that preceded it. Getting that wrong is worth about 24x in reader stall
 * (measured: {@code docs/design/read-only-model-followers.md} §"This is a property of how the lock is scoped").
 * Implementations of this interface should assume they are called under whatever discipline the follower provides
 * and should not add their own locking unless they own state the follower cannot see.
 *
 * @param <T> the derived value. May be immutable (a query result) or mutable and long-lived (an EMF resource); the
 *            contract is about correspondence to the replica, not about immutability.
 */
public interface ProjectionCache<T> {

    /**
     * The derived value as of {@link #version()}. May rebuild on demand, so a caller that wants the read to be
     * cheap should know which implementation it is holding — that is the whole point of choosing between them.
     */
    T projection();

    /** The replica version {@link #projection()} corresponds to; {@code null} before the first {@link #onAdvanced}. */
    VersionId version();

    /**
     * The replica has advanced to {@code head} by applying {@code span}, and is already at {@code head}.
     *
     * <p>{@code span} is the operation sequence <b>as recorded</b>. An implementation that applies it incrementally
     * must apply it as given and must not canonize it first: {@code SynchronizationController.applyRaw} documents
     * why — canonizing can annihilate an index-bearing pair that was not a no-op, and silently diverge the result.
     * That hazard is the reason {@link #verify()} exists.
     *
     * <p>An empty span is legal and means the version advanced without touching the model.
     */
    void onAdvanced(VersionId head, List<AbstractOperation> span);

    /**
     * Checks that this projection still corresponds to the replica, and describes the first difference if it does
     * not. Empty means consistent.
     *
     * <p><b>Why this is on the interface rather than in the tests.</b> The options divide into those that rebuild
     * from the replica — which cannot drift, and for which this is trivially empty — and those that mutate state in
     * place, which can drift with nothing to notice. A stateful implementation that cannot answer this question is
     * one whose failure mode is a wrong answer served indefinitely, so answering it is part of being an
     * implementation, not part of being tested. Sampling it in production is the intended use; the cost is a
     * rebuild, so sample, do not run it per read.
     *
     * <p>An implementation that returns empty without checking will still be caught by
     * {@code ProjectionCacheContract}, which compares against an independent derivation rather than trusting this.
     */
    Optional<String> verify();
}
