package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The shared mechanism behind every <b>stateful</b> caching option — a value materialized once from the replica and
 * then <em>folded forward</em> one span at a time, rather than rebuilt. Options D (live projection), E (incremental
 * index) and D+F (buffered incremental) of {@code docs/published/where-the-cache-goes.html} differ in what they
 * hold and how they publish it; they do not differ in this.
 *
 * <p>A subclass supplies two things:
 *
 * <ul>
 *   <li>{@link #derive(Project)} — build the value from the replica as it stands. Must be <b>pure</b>: same
 *       replica, same value.</li>
 *   <li>{@link #fold(Object, VersionId, List)} — advance the value by one span, in place.</li>
 * </ul>
 *
 * <p>Everything else is here: the version stamp, the counters, the sampling verifier, and — the reason this class
 * exists rather than an interface — {@link #verify()}.
 *
 * <h2>Why the rebuild is mandatory, not optional</h2>
 *
 * <p>The two methods above are not symmetric in how they can fail. {@code derive} is checked constantly, because it
 * runs on every cold start. {@code fold} is where an option-D or option-E implementation goes wrong: a mishandled
 * operation kind, a dropped notification, an index that forgot to un-index a deleted element. None of those throw.
 * The projection keeps answering, quickly, and wrongly, for as long as the process lives.
 *
 * <p>So this class defines {@code verify()} as <b>{@code derive} compared against the folded value</b>, and there
 * is no way for a subclass to have one without the other. That is the whole trade: you may only fold forward if
 * you can also say what the answer should have been. {@code SynchronizationController.applyRaw} documents the
 * same hazard one layer down, for the replica itself.
 *
 * <p><b>The span is folded as recorded, never canonized.</b> A subclass must not reorder or simplify it first:
 * canonizing can annihilate an index-bearing pair that was not a no-op, which is precisely the silent divergence
 * {@code verify()} exists to catch.
 *
 * <h2>Threading</h2>
 *
 * <p>Not internally synchronized, by design. Register it with a {@link GuardedReplica} — ideally through
 * {@link GuardedReplica#registerNew}, which closes the window between materializing and subscribing — and it is
 * advanced under the write lock and read under the read lock. Read it through
 * {@link GuardedReplica#readProjection}, never by calling {@link #projection()} directly.
 *
 * <p>{@link #fold} runs inside the write lock, so it is on the reader-stall path: its cost is the price this
 * family of options pays for cheap reads. A fold too expensive to sit there is the signal to move to a
 * double-buffered variant, where the work happens off-lock and only a reference swap happens under it.
 *
 * @param <T> the derived value — mutable and long-lived, since folding in place is the point
 */
public abstract class IncrementalProjection<T> implements ProjectionCache<T> {

    private final Project replica;
    private final T projection;

    private final AtomicLong operationsApplied = new AtomicLong();
    private final AtomicLong advances = new AtomicLong();
    private final AtomicLong verifications = new AtomicLong();

    private volatile VersionId version;

    /**
     * @param replica the follower's neutral replica; read, never written. {@link #verify()} re-derives from it, so
     *                it must be the same object the follower advances
     * @param initial the value as materialized from {@code replica} at {@code at}. Passed in rather than obtained
     *                by calling {@link #derive} so that no overridable method runs before the subclass's own
     *                fields are assigned; a subclass typically routes both through one static helper
     * @param at      the version {@code replica} currently reflects, or {@code null} if it has not been advanced
     */
    protected IncrementalProjection(Project replica, T initial, VersionId at) {
        this.replica = Objects.requireNonNull(replica, "replica");
        this.projection = Objects.requireNonNull(initial, "initial");
        this.version = at;
    }

    /**
     * Builds the value from {@code replica} as it stands — the cold start, and the oracle {@link #verify()} checks
     * the folded value against. Must be pure: a derivation that reads the clock, a counter or anything but the
     * model makes every verification a false report.
     */
    protected abstract T derive(Project replica);

    /**
     * Advances {@code projection} by one span, in place. The replica is <b>already at {@code head}</b> when this
     * runs, so a fold that needs before-state must take it from the operations rather than from the replica.
     *
     * <p>Runs inside the follower's write lock. Keep it proportional to the span, not to the model.
     */
    protected abstract void fold(T projection, VersionId head, List<AbstractOperation> span);

    /**
     * Describes the first difference between a fresh derivation and the folded value, or empty if they agree.
     *
     * <p>The default is value equality, which is right for a neutral index built out of collections and records.
     * Override it when the value has no meaningful {@code equals} — an EMF resource, say — or when a
     * field-by-field description would make a divergence report actionable rather than merely alarming.
     *
     * @param expected a fresh derivation from the replica
     * @param actual   this projection's folded value
     */
    protected Optional<String> difference(T expected, T actual) {
        return Objects.equals(expected, actual)
                ? Optional.empty()
                : Optional.of("the projection at " + version + " does not match a fresh derivation from the replica");
    }

    /** The folded value. Read it through {@link GuardedReplica#readProjection}; direct calls race the applier. */
    @Override
    public final T projection() {
        return projection;
    }

    @Override
    public final VersionId version() {
        return version;
    }

    @Override
    public final void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        fold(projection, head, span);
        operationsApplied.addAndGet(span.size());
        advances.incrementAndGet();
        this.version = head;
    }

    /**
     * Re-derives from the replica and compares. Empty means the folded value still corresponds.
     *
     * <p>Costs a full derivation, so sample it rather than running it per read — and run it where nobody waits on
     * it. See {@link #samplingVerifier}.
     */
    @Override
    public final Optional<String> verify() {
        verifications.incrementAndGet();
        return difference(derive(replica), projection);
    }

    /**
     * A version listener that verifies every {@code everyNth} advance and reports any divergence to
     * {@code onDivergence}. Register it with {@link GuardedReplica#addVersionListener}, which fires listeners off
     * <b>both</b> locks — that is what makes periodic verification affordable, because the derivation it performs
     * would otherwise stall every reader for its full cost.
     *
     * <p><b>Off both locks means the derivation is not a snapshot.</b> A span landing mid-verification leaves this
     * comparing a folded value at one version against a derivation straddling two, so a false report is possible.
     * Treat a complaint as a reason to investigate, and re-check definitively under the read guard —
     * {@code guarded.read(ignored -> projection.verify())} — which costs the applier a little staleness and costs
     * readers nothing.
     *
     * @param everyNth     verify on every nth advance; 1 verifies every time, which is a test setting
     * @param onDivergence called with the description when the projection has drifted. Treat a call as a defect:
     *                     the projection is serving wrong answers, and re-deriving it is the only repair
     */
    public final Consumer<VersionId> samplingVerifier(int everyNth, Consumer<String> onDivergence) {
        if (everyNth < 1) {
            throw new IllegalArgumentException("everyNth must be >= 1, was " + everyNth);
        }
        Objects.requireNonNull(onDivergence, "onDivergence");
        return head -> {
            if (advances.get() % everyNth == 0) {
                verify().ifPresent(onDivergence);
            }
        };
    }

    /** A snapshot of the counters. */
    public final Stats stats() {
        return new Stats(operationsApplied.get(), advances.get(), verifications.get());
    }

    /**
     * @param operationsApplied operations folded into the value since it was built. Compare it against the sum of
     *                          the span sizes: if it stops matching, the projection is no longer incremental
     * @param advances          spans folded
     * @param verifications     times {@link #verify()} ran — each one a full derivation
     */
    public record Stats(long operationsApplied, long advances, long verifications) {}
}
