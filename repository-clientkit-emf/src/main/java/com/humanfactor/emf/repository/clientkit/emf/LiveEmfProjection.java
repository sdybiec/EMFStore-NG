package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.clientkit.projection.IncrementalProjection;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Option D of {@code docs/published/where-the-cache-goes.html}: one live EMF model, kept in step with the neutral
 * replica by applying each span to it rather than rebuilding it. Reads are typed and cost nothing;
 * the price is paid on the write path, inside the follower's write lock.
 *
 * <p><b>When to use it.</b> On a metamodel without feature maps, this is the whole answer — a realistic change
 * package costs 0.4–0.7 µs per operation to apply, flat from 1,000 to 32,000 elements, so there is no throughput
 * ceiling to design around and no reason to reach for the double-buffered variants. On a metamodel <em>with</em> a
 * feature map the same work costs ~93 µs per operation and grows with the map, and the option set on that page
 * starts to earn its keep. Check your metamodel before choosing.
 *
 * <p><b>It is stateful, so it can drift — and that is the interesting part.</b> Options that rebuild from the
 * replica cannot diverge; this one mutates a model in place, over and over, and nothing about a wrong answer looks
 * wrong. {@link IncrementalProjection} is where that concern lives: it defines {@code verify()} as
 * {@link #derive} compared against the folded value, so this class cannot fold forward without also being able to
 * say what the answer should have been. {@link IncrementalProjection#samplingVerifier samplingVerifier} runs that
 * check periodically in production, registered as a {@link GuardedReplica#addVersionListener version listener} so
 * the rebuild happens <b>off both locks</b> — a verification inside the write lock would stall every reader for the
 * length of a full rebuild, which is the exact cost this option exists to avoid.
 *
 * <p><b>What is left here is the EMF-specific half</b>, which is all a binding of this family should be: how to
 * materialize the model ({@link #derive}), how to advance it ({@link #fold}), and how to compare two of them
 * ({@link #difference}). The version stamp, the counters, the sampling verifier and the rebuild-and-compare
 * definition of {@code verify()} are shared with every other stateful option — including neutral ones, which is
 * the point of the base class living in {@code repository-clientkit} rather than here.
 *
 * <p><b>Why the incremental apply needs no new code.</b> {@link EmfProject} is a {@link Project} implemented over a
 * live {@link XMIResource}, so a neutral operation applied to it mutates EMF directly. That is the same seam the
 * editing client already uses, which means this projection replays a span through exactly the machinery the rest of
 * the system replays it through — not a second implementation that could disagree with the first.
 *
 * <p>The span is applied <b>as recorded</b>, never canonized: {@code SynchronizationController.applyRaw} documents
 * why, and a projection has the same exposure as the replica.
 *
 * <h2>Threading</h2>
 *
 * <p>Not internally synchronized, by design: it expects to be registered with a {@link GuardedReplica} — through
 * {@link GuardedReplica#registerNew}, which leaves no window for a span to land between materializing and
 * subscribing — and is then advanced under the write lock and read under the read lock. Read it through
 * {@link GuardedReplica#readProjection}, never by calling {@link #projection()} directly — a caller who does that
 * is reading an EMF model that the applier may be mutating.
 */
public final class LiveEmfProjection extends IncrementalProjection<XMIResource> {

    private final EPackage metamodel;
    private final EmfModelMapper mapper;
    private final EmfProject live;

    /**
     * Builds the projection from {@code replica} as it stands — one full materialization, the cold start this
     * option pays once instead of per version.
     *
     * @param replica   the follower's neutral replica; read, never written
     * @param metamodel the {@link EPackage} the projection is typed against
     * @param at        the version {@code replica} currently reflects
     */
    public LiveEmfProjection(Project replica, EPackage metamodel, VersionId at) {
        this(replica, metamodel, at, new EmfModelMapper());
    }

    public LiveEmfProjection(Project replica, EPackage metamodel, VersionId at, EmfModelMapper mapper) {
        // The cold start and the verification rebuild go through the same static helper, so the value this is
        // constructed with and the value verify() compares against cannot drift apart.
        super(replica, materialize(replica, Objects.requireNonNull(metamodel, "metamodel"),
                Objects.requireNonNull(mapper, "mapper")), at);
        this.metamodel = metamodel;
        this.mapper = mapper;
        this.live = new EmfProject(projection(), metamodel);
    }

    private static XMIResource materialize(Project replica, EPackage metamodel, EmfModelMapper mapper) {
        return mapper.toResource(replica, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("projection.xmi"));
    }

    /**
     * Re-materializes the model from the replica — the oracle {@link #verify()} checks the live one against, and
     * the same code path that built it.
     */
    @Override
    protected XMIResource derive(Project replica) {
        return materialize(replica, metamodel, mapper);
    }

    /**
     * Applies the span to the live model. Runs under the follower's write lock, so it is on the reader-stall path:
     * cost is O(span x per-operation apply cost), which is the trade this option makes against rebuilding.
     *
     * <p>{@code projection} is this projection's own resource, which {@link #live} already wraps; the parameter is
     * the base class handing back what it holds rather than a second model.
     */
    @Override
    protected void fold(XMIResource projection, VersionId head, List<AbstractOperation> span) {
        for (AbstractOperation op : span) {
            op.apply(live);
        }
    }

    /**
     * Compares a fresh materialization against the live model, naming the first element that differs.
     *
     * <p>An {@code XMIResource} has no value equality, so the base class's default would compare object identity
     * and report a divergence on every check. Both sides are instead mapped back through
     * {@link EmfModelMapper#toProject} and compared there: any asymmetry in the neutral-to-EMF round trip cancels
     * out, EMF object identity — expected to differ, since one side was just built and the other has been mutated
     * in place — is ignored, and what is left is a genuine difference in an attribute, a reference or the element
     * set.
     */
    @Override
    protected Optional<String> difference(XMIResource expected, XMIResource actual) {
        return firstDifference(mapper.toProject(expected), mapper.toProject(actual));
    }

    @Override
    public String toString() {
        return "LiveEmfProjection[@" + version() + ", " + metamodel.getNsURI() + "]";
    }

    /** Names the first element that differs, so a divergence report is actionable rather than merely alarming. */
    private static Optional<String> firstDifference(Project expected, Project actual) {
        for (ModelElementId id : expected.elementIds()) {
            if (!actual.contains(id)) {
                return Optional.of("missing from the projection: " + id);
            }
            ModelElement mine = actual.element(id);
            ModelElement theirs = expected.element(id);
            if (!theirs.equals(mine)) {
                return Optional.of("element " + id + " differs — replica has " + theirs + ", projection has " + mine);
            }
        }
        for (ModelElementId id : actual.elementIds()) {
            if (!expected.contains(id)) {
                return Optional.of("stale in the projection, deleted from the replica: " + id);
            }
        }
        return Optional.empty();
    }
}
