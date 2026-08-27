package com.humanfactor.emf.repository.clientkit.projection;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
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
 * <p>Deliberately not thread-safe and deliberately not lazy about correctness: {@link #projection()} rebuilds
 * whenever the replica has moved, so a caller that reads far more often than the replica advances pays the rebuild
 * per version rather than per read, and one that reads rarely pays it per read. Both are the documented cost of
 * option C.
 *
 * @param <T> the derived value
 */
public final class RebuildingProjectionCache<T> implements ProjectionCache<T> {

    private final Project replica;
    private final Function<Project, T> deriver;

    private VersionId version;
    private T cached;
    private boolean stale = true;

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
        this.version = at;
    }

    @Override
    public T projection() {
        if (stale) {
            cached = deriver.apply(replica);
            stale = false;
        }
        return cached;
    }

    @Override
    public VersionId version() {
        return version;
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        // The span is not read: this implementation rebuilds from the replica, which the follower has already
        // advanced. That is exactly why it cannot diverge, and exactly why it cannot be cheap.
        this.version = head;
        this.stale = true;
    }

    @Override
    public Optional<String> verify() {
        // Nothing is retained across an advance, so there is nothing that could have drifted. Rebuilding here to
        // "prove" it would compare a fresh derivation against a fresh derivation.
        return Optional.empty();
    }
}
