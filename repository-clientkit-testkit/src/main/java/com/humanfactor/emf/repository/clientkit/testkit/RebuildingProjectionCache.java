package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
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
 * <p><b>It is the oracle, not a stand-in.</b> The other fakes in this testkit stand in for something real during a
 * test. This one defines what "correct" means: a projection is correct exactly when it equals what this would have
 * produced. It cannot drift, because it holds nothing between reads that could drift — which makes it useless as a
 * cache under a high commit rate and ideal as the thing every other implementation is compared against.
 * {@code ProjectionCacheContract} uses it in precisely that role.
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
