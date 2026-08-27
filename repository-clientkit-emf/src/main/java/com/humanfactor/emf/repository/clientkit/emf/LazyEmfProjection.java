package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.clientkit.projection.RebuildingProjectionCache;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Option C of {@code docs/published/where-the-cache-goes.html}: <b>build the EMF resource on demand, cache it,
 * stamp it with the version it came from.</b> A commit throws the cached model away; the next read materializes a
 * fresh one from the replica.
 *
 * <p><b>The trade against {@link LiveEmfProjection} (option D)</b> is not subtle, and it is the only thing to
 * decide between them:
 *
 * <ul>
 *   <li>This one pays a <b>full materialization per version that is actually read</b>, on the reading thread. It
 *       skips versions nobody looks at entirely, and it cannot drift — there is nothing held across an advance
 *       that could.</li>
 *   <li>Option D pays <b>one materialization ever</b> and then the cost of each span, inside the write lock. It is
 *       far cheaper under a high commit rate, and it is stateful, so it needs {@code verify()} to catch the wrong
 *       answers it can start serving.</li>
 * </ul>
 *
 * <p>So: reads-per-version high, or commits frequent enough that most versions go unread — this one. Otherwise
 * option D. The published page has the measurements; the short version is that on a metamodel without feature maps
 * option D's incremental apply is cheap enough that this one rarely wins, and on a metamodel <em>with</em> one the
 * rebuild tail here is the thing to watch.
 *
 * <p><b>Correctness is free here, and that is the point.</b> {@link #verify()} has nothing to check: a projection
 * that retains nothing across an advance cannot have drifted from the replica. That is why this shape is what the
 * conformance contract compares every other option against.
 *
 * <p>Be precise about what that does and does not buy. Invalidation is driven by the version stamp, not by
 * watching the replica, so this option is <em>not</em> immune to never being told — a projection that misses a
 * span goes on answering from the version it last heard about. What it cannot do is answer <em>incoherently</em>:
 * what it serves is always a faithful materialization of some real version, with {@link #version()} naming it.
 * Option D in the same position serves a hybrid — some elements advanced, some not, a state the model was never
 * in — and only a rebuild-and-compare notices. Stale and visibly so, against wrong and silent, which is the same
 * distinction the follower itself draws when the repository goes away.
 *
 * <h2>Threading</h2>
 *
 * <p>Register it with a {@link GuardedReplica} — through {@link GuardedReplica#registerNew}, which leaves no
 * window for a span to land between construction and subscription — and read it through
 * {@link GuardedReplica#readProjection}, never by calling {@link #projection()} directly. That matters more here
 * than it looks: {@code projection()} <b>materializes on the reading thread</b> when the replica has moved, so it
 * reads the replica while doing so. Under the read guard that is safe against the applier and costs the applier a
 * little staleness; outside it, it races the applier.
 *
 * <p><b>The guard does not exclude other readers</b> — its read lock is shared, which is the whole point of it.
 * Concurrent readers arriving at a version nobody has materialized yet are handled one layer down, by
 * {@link RebuildingProjectionCache}, which single-flights the derivation so eight readers cost one materialization
 * rather than eight. That is worth knowing rather than assuming: it is exactly what this option lacked until an
 * audit read it against option B, and the failure it caused was expensive rather than merely wasteful.
 */
public final class LazyEmfProjection implements ProjectionCache<XMIResource> {

    // Composed, not reimplemented: the derive-on-read, discard-on-advance mechanism is metamodel-neutral and
    // already exists. What is EMF-specific about option C is only the deriver, which is the line below.
    private final RebuildingProjectionCache<XMIResource> delegate;
    private final EPackage metamodel;

    /**
     * @param replica   the follower's neutral replica; read, never written
     * @param metamodel the {@link EPackage} the projection is typed against
     * @param at        the version {@code replica} currently reflects, or {@code null} if it has not been advanced
     */
    public LazyEmfProjection(Project replica, EPackage metamodel, VersionId at) {
        this(replica, metamodel, at, new EmfModelMapper());
    }

    public LazyEmfProjection(Project replica, EPackage metamodel, VersionId at, EmfModelMapper mapper) {
        Objects.requireNonNull(replica, "replica");
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
        Objects.requireNonNull(mapper, "mapper");
        this.delegate = new RebuildingProjectionCache<>(replica,
                model -> EmfProjections.materialize(model, metamodel, mapper), at);
    }

    /**
     * The typed model as of {@link #version()}, materialized now if the replica has moved since the last read.
     * Call it through {@link GuardedReplica#readProjection} — see the class javadoc on why that matters here.
     */
    @Override
    public XMIResource projection() {
        return delegate.projection();
    }

    @Override
    public VersionId version() {
        return delegate.version();
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        // The span is not read: this option rebuilds from the replica, which the follower has already advanced.
        delegate.onAdvanced(head, span);
    }

    /** Always empty: nothing is retained across an advance, so nothing can have drifted. */
    @Override
    public Optional<String> verify() {
        return delegate.verify();
    }

    @Override
    public String toString() {
        return "LazyEmfProjection[@" + version() + ", " + metamodel.getNsURI() + "]";
    }
}
