package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.projection.GuardedReplica;
import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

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
 * wrong. {@link #verify()} is the answer: rebuild from the replica and compare. Use
 * {@link #samplingVerifier(int, Consumer)} to run it periodically in production, registered as a
 * {@link GuardedReplica#addVersionListener version listener} so the rebuild happens <b>off both locks</b> — a
 * verification inside the write lock would stall every reader for the length of a full rebuild, which is the exact
 * cost this option exists to avoid.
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
 * <p>Not internally synchronized, by design: it expects to be registered with a {@link GuardedReplica}, which
 * advances it under the write lock and hands out reads under the read lock. Read it through
 * {@link GuardedReplica#readProjection}, never by calling {@link #projection()} directly — a caller who does that
 * is reading an EMF model that the applier may be mutating.
 */
public final class LiveEmfProjection implements ProjectionCache<XMIResource> {

    private final Project replica;
    private final EPackage metamodel;
    private final EmfModelMapper mapper;
    private final XMIResource resource;
    private final EmfProject live;

    private final AtomicLong operationsApplied = new AtomicLong();
    private final AtomicLong verifications = new AtomicLong();
    private final AtomicLong advances = new AtomicLong();

    private volatile VersionId version;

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
        this.replica = Objects.requireNonNull(replica, "replica");
        this.metamodel = Objects.requireNonNull(metamodel, "metamodel");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.version = at;
        this.resource = mapper.toResource(replica, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("projection.xmi"));
        this.live = new EmfProject(resource, metamodel);
    }

    /**
     * The live typed model. Call it through {@link GuardedReplica#readProjection}; calling it directly races the
     * applier, and an EMF model read mid-mutation does not fail loudly.
     */
    @Override
    public XMIResource projection() {
        return resource;
    }

    @Override
    public VersionId version() {
        return version;
    }

    /**
     * Applies the span to the live model. Runs under the follower's write lock, so it is on the reader-stall path:
     * cost is O(span x per-operation apply cost), which is the trade this option makes against rebuilding.
     */
    @Override
    public void onAdvanced(VersionId head, List<AbstractOperation> span) {
        Objects.requireNonNull(head, "head");
        Objects.requireNonNull(span, "span");
        for (AbstractOperation op : span) {
            op.apply(live);
        }
        operationsApplied.addAndGet(span.size());
        advances.incrementAndGet();
        this.version = head;
    }

    /**
     * Rebuilds from the replica and compares, naming the first element that differs. Empty means the projection
     * still corresponds to the replica.
     *
     * <p>Both sides are compared through {@link EmfModelMapper#toProject}, so any asymmetry in the neutral-to-EMF
     * round trip cancels out and what is left is a genuine difference in the model. Costs a full rebuild — sample
     * it, and sample it off the write lock.
     */
    @Override
    public Optional<String> verify() {
        verifications.incrementAndGet();
        Project fromLive = mapper.toProject(resource);
        XMIResource rebuilt = mapper.toResource(replica, metamodel, mapper.newResourceSet(metamodel),
                URI.createURI("verify.xmi"));
        Project fromReplica = mapper.toProject(rebuilt);
        return firstDifference(fromReplica, fromLive);
    }

    /**
     * A version listener that verifies every {@code everyNth} advance and reports any divergence to
     * {@code onDivergence}. Register it with {@link GuardedReplica#addVersionListener}, which fires listeners off
     * both locks — that is what makes periodic verification affordable in production, because the rebuild it
     * performs would otherwise stall every reader.
     *
     * @param everyNth     verify on every nth advance; 1 verifies every time, which is a test setting
     * @param onDivergence called with the description when the projection has drifted. Treat a call as a defect:
     *                     the projection is serving wrong answers and rebuilding it is the only repair
     */
    public Consumer<VersionId> samplingVerifier(int everyNth, Consumer<String> onDivergence) {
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

    /** @param operationsApplied operations replayed into the live model since it was built
     *  @param advances          spans applied
     *  @param verifications     times {@link #verify()} ran — each one a full rebuild */
    public record Stats(long operationsApplied, long advances, long verifications) {}

    public Stats stats() {
        return new Stats(operationsApplied.get(), advances.get(), verifications.get());
    }

    @Override
    public String toString() {
        return "LiveEmfProjection[@" + version + ", " + metamodel.getNsURI() + "]";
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
