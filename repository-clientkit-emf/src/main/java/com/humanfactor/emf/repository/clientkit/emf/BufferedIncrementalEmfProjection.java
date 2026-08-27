package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.BufferedIncrementalProjection;
import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.ReadGuard;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Option D+F for EMF: <b>two {@link LiveEmfProjection}s in lockstep</b>, one serving while the other is folded.
 * Option D's per-commit cost with option F's refusal to make a reader wait — at twice the EMF work, done off the
 * follower's write lock.
 *
 * <p><b>When this is the answer, and it usually is not.</b> The doubled work is only worth taking off the lock
 * when a single incremental apply is slow enough to matter as a reader stall. On the published page's
 * measurements that means a feature map, where applying a 500-operation package costs tens of milliseconds; on an
 * ordinary metamodel the same package costs 0.3 ms and plain {@link LiveEmfProjection} is simply the answer.
 * Reach for this only when a measurement against <em>your</em> metamodel says the stall is real.
 *
 * <p><b>And it is the one option with a throughput ceiling.</b> Spans cannot be coalesced — each buffer must see
 * each one exactly once — so a commit rate past what the folds can sustain makes staleness grow without bound
 * rather than settle. {@link BufferedIncrementalProjection.Stats#pending()} is where that becomes visible.
 *
 * <p><b>Read it through {@link #read}</b>, not through {@link GuardedReplica#readProjection}: the buffers have
 * their own locks, and the replica's read lock does not protect them. The reasoning is on
 * {@link BufferedIncrementalProjection}.
 */
public final class BufferedIncrementalEmfProjection implements ProjectionCache<XMIResource>, AutoCloseable {

    private final BufferedIncrementalProjection<XMIResource> delegate;
    private final EPackage metamodel;

    /**
     * @param guard     the replica's read guard — both buffers are materialized inside it
     * @param metamodel the {@link EPackage} both buffers are typed against
     * @param at        the version the replica currently reflects
     */
    public BufferedIncrementalEmfProjection(ReadGuard guard, EPackage metamodel, VersionId at) {
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
        // A mapper per buffer: each holds its own resource set, and the two must share nothing.
        this.delegate = new BufferedIncrementalProjection<>(guard,
                replica -> new LiveEmfProjection(replica, metamodel, at, new EmfModelMapper()), at);
    }

    /** Runs {@code query} against the serving model, holding it still for the duration. The supported read path. */
    public <R> R read(Function<XMIResource, R> query) {
        return delegate.read(query);
    }

    /** The serving model, for the seam. Safe only inside {@link #read}. */
    @Override
    public XMIResource projection() {
        return delegate.projection();
    }

    /** The version the serving buffer has reached — behind the replica by up to one span. */
    @Override
    public VersionId version() {
        return delegate.version();
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        delegate.onAdvanced(head, span);
    }

    /** Rebuilds from the replica and compares against the serving buffer — both buffers are stateful and can drift. */
    @Override
    public Optional<String> verify() {
        return delegate.verify();
    }

    /** Waits, bounded, until every queued span has reached both buffers. */
    public boolean awaitSettled(Duration timeout) throws InterruptedException {
        return delegate.awaitSettled(timeout);
    }

    public BufferedIncrementalProjection.Stats stats() {
        return delegate.stats();
    }

    @Override
    public void close() {
        delegate.close();
    }

    @Override
    public String toString() {
        return "BufferedIncrementalEmfProjection[serving " + version() + ", " + metamodel.getNsURI() + "]";
    }
}
