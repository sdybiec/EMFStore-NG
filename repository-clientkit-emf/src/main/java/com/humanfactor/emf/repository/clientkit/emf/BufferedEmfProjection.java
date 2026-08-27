package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.BufferedProjection;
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
import java.util.concurrent.ScheduledExecutorService;

/**
 * Option F of {@code docs/published/where-the-cache-goes.html} for EMF: {@link LazyEmfProjection} with the
 * materialization moved off the reading thread. Reads land on a finished model and never wait for one to be built;
 * the price is that the model they land on may be a version behind.
 *
 * <p><b>Choosing between the three typed options.</b> They differ in where the cost goes, and nowhere else:
 *
 * <ul>
 *   <li>{@link LiveEmfProjection} (D) charges the <b>write lock</b> — cheapest in total work, but every consumer
 *       waits for every commit's replay.</li>
 *   <li>{@link LazyEmfProjection} (C) charges the <b>first reader after a commit</b> — no write-lock cost, but that
 *       one reader wears a full materialization.</li>
 *   <li>This one charges a <b>background thread</b>, and charges consumers staleness instead. Nobody waits for a
 *       materialization; readers may be one refresh behind.</li>
 * </ul>
 *
 * <p>On a metamodel without feature maps a materialization is tens of milliseconds and option D is usually simply
 * the answer. This option earns its keep when a materialization is long enough that a reader wearing one is
 * unacceptable — which on the page's measurements means a feature map, where the rebuild runs to hundreds of
 * milliseconds and grows with the map.
 *
 * <p><b>Read the caveat on {@link BufferedProjection} about the fair lock</b> before assuming "reads never block"
 * is unconditional here. A materialization long enough to want this option is also long enough for the effect that
 * caveat describes, and the snapshotting guard it shows is the answer.
 *
 * <p>Like every option in this family it cannot drift — each refresh is a complete derivation — so {@link #verify()}
 * has nothing to check. It can be <em>stale</em>, which is the point, and {@link #version()} says by how much.
 */
public final class BufferedEmfProjection implements ProjectionCache<XMIResource>, AutoCloseable {

    private final BufferedProjection<XMIResource> delegate;
    private final EPackage metamodel;

    /**
     * @param guard     the replica's read guard — a {@link GuardedReplica} is one
     * @param metamodel the {@link EPackage} the projection is typed against
     * @param staleness how long a commit may wait before a rebuild fires; advances inside the window coalesce
     * @param at        the version the replica currently reflects
     */
    public BufferedEmfProjection(ReadGuard guard, EPackage metamodel, Duration staleness, VersionId at) {
        this(guard, metamodel, staleness, at, new EmfModelMapper(), null);
    }

    public BufferedEmfProjection(ReadGuard guard, EPackage metamodel, Duration staleness, VersionId at,
                                 EmfModelMapper mapper, ScheduledExecutorService scheduler) {
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
        Objects.requireNonNull(mapper, "mapper");
        this.delegate = new BufferedProjection<>(guard,
                model -> EmfProjections.materialize(model, metamodel, mapper), staleness, at, scheduler);
    }

    /** The most recently published model. Never blocks on a rebuild. */
    @Override
    public XMIResource projection() {
        return delegate.projection();
    }

    /** The version {@link #projection()} was materialized from — behind the replica by up to one refresh. */
    @Override
    public VersionId version() {
        return delegate.version();
    }

    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        delegate.onAdvanced(head, span);
    }

    /** Always empty: every published model is a complete materialization, so there is no state to drift. */
    @Override
    public Optional<String> verify() {
        return delegate.verify();
    }

    /** Materializes now on the calling thread — for a caller that must read its own commit back immediately. */
    public void refreshNow() {
        delegate.refreshNow();
    }

    /** Waits, bounded, until no rebuild is pending. */
    public boolean awaitSettled(Duration timeout) throws InterruptedException {
        return delegate.awaitSettled(timeout);
    }

    public BufferedProjection.Stats stats() {
        return delegate.stats();
    }

    @Override
    public void close() {
        delegate.close();
    }

    @Override
    public String toString() {
        return "BufferedEmfProjection[serving " + version() + ", " + metamodel.getNsURI() + "]";
    }
}
