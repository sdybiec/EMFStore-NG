package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.projection.ProjectionCache;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link ProjectionCache} must satisfy (ADR 0004 conformance TCK;
 * {@code docs/design/projection-cache-reference-implementations.md} phase 1). Extend it, return a fresh cache from
 * {@link #cacheOver}, and the same cases pin a memo, a lazy projection, a live EMF projection and a
 * double-buffered pair to identical observable behaviour.
 *
 * <p><b>The central test is rebuild-equivalence</b>, and it is the reason this contract exists at all. Options that
 * rebuild from the replica cannot drift; options that mutate a projection in place can, and the failure is silent —
 * a wrong answer served indefinitely, with no exception and no log line. {@link #projectionMatchesAFreshDerivationAtEveryVersion}
 * drives a cache through a long randomised sequence of spans and compares it at <em>every</em> version against an
 * independent derivation from the replica. That comparison does not consult {@link ProjectionCache#verify()}, so an
 * implementation whose self-check is a lie is still caught.
 *
 * <p><b>Supply a pure deriver.</b> The contract's claim is that your cache equals {@code deriver.apply(replica)}.
 * If the deriver reads a clock, a counter or an identity hash, every comparison fails and the failure is yours, not
 * the cache's.
 *
 * <p><b>Override {@link #assertProjectionsEqual} when {@code T} has no value equality.</b> A neutral query result is
 * usually a list or a map and compares with {@code equals}; an EMF {@code Resource} does not, and an EMF binding
 * must compare structurally (for instance via {@code EcoreUtil.equals} or by serializing both). That hook is the
 * one place the neutral contract admits it cannot know what equality means for a typed projection.
 *
 * @param <T> the derived value the implementation under test produces
 */
public abstract class ProjectionCacheContract<T> {

    /** Operations per span, and spans per randomised run. Small enough to stay fast, long enough to drift. */
    private static final int SPANS = 40;
    private static final int SEED_ELEMENTS = 25;

    // ---- what an implementation must supply ---------------------------------------------------------------------

    /**
     * A fresh cache over {@code replica}, deriving with {@code deriver}. The replica is empty of versions and
     * already seeded with elements; the cache must not mutate it.
     */
    protected abstract ProjectionCache<T> cacheOver(Project replica, Function<Project, T> deriver);

    /**
     * The reference derivation — a <b>pure</b> function of the replica. The default derives a stable, value-equal
     * summary of the whole model, which is what most neutral implementations want; override to derive whatever
     * your cache actually holds.
     */
    protected Function<Project, T> deriver() {
        @SuppressWarnings("unchecked")
        Function<Project, T> summary = project -> (T) summarize(project);
        return summary;
    }

    /** Compares two derived values. Override where {@code T} has no meaningful {@code equals}. */
    protected void assertProjectionsEqual(T expected, T actual, String message) {
        assertEquals(expected, actual, message);
    }

    /**
     * Called after every advance, before the contract looks at the cache. The default does nothing, which holds
     * every synchronous implementation to the strict reading: <b>the projection corresponds to the replica the
     * instant the advance returns.</b>
     *
     * <p>Override it only for a cache that publishes <em>asynchronously</em> — option F is the one implementation
     * that does, deliberately, because not blocking a reader is the whole of what it buys. For those, the contract
     * measures eventual correspondence instead: the same claim, after the cache has settled. Waiting here rather
     * than weakening the assertions keeps the difference visible in exactly one place, and keeps every other
     * implementation held to the stronger version.
     *
     * <p>Wait for a condition with a bounded timeout; never sleep for a duration.
     */
    protected void settle(ProjectionCache<T> cache) {
        // synchronous by default
    }

    // ---- the contract -------------------------------------------------------------------------------------------

    @Test
    void beforeTheFirstAdvanceTheVersionIsNull() {
        Fixture<T> fixture = fixture();
        assertNull(fixture.cache().version(), "a cache that has not been advanced corresponds to no version");
    }

    @Test
    void projectionTracksTheVersionItWasAdvancedTo() {
        Fixture<T> fixture = fixture();
        VersionId head = VersionId.of("v1");
        fixture.advance(head, fixture.attributeSpan(1));
        assertEquals(head, fixture.cache().version(), "version() must report the version last advanced to");
    }

    @Test
    void anEmptySpanStillAdvancesTheVersion() {
        Fixture<T> fixture = fixture();
        fixture.advance(VersionId.of("v1"), List.of());
        assertEquals(VersionId.of("v1"), fixture.cache().version(),
                "a version can advance without touching the model; the cache must follow it");
        assertProjectionsEqual(fixture.derive(), fixture.cache().projection(),
                "an empty span must leave the projection correct, not merely unchanged");
    }

    @Test
    void readingTwiceWithoutAnAdvanceIsStable() {
        Fixture<T> fixture = fixture();
        fixture.advance(VersionId.of("v1"), fixture.attributeSpan(3));
        T first = fixture.cache().projection();
        T second = fixture.cache().projection();
        assertProjectionsEqual(first, second, "two reads at the same version must agree");
    }

    /**
     * The one that matters. A long randomised sequence of mixed spans, compared against an independent derivation
     * at every step — so a cache that mishandles one operation kind fails here even if it handles the other kinds,
     * and even if its own {@code verify()} claims it is fine.
     */
    @Test
    void projectionMatchesAFreshDerivationAtEveryVersion() {
        Fixture<T> fixture = fixture();
        for (int i = 1; i <= SPANS; i++) {
            VersionId head = VersionId.of("v" + i);
            fixture.advance(head, fixture.mixedSpan(i));
            assertProjectionsEqual(fixture.derive(), fixture.cache().projection(),
                    "projection diverged from the replica at " + head + " (span " + i + " of " + SPANS + ")");
        }
    }

    @Test
    void selfCheckAgreesThroughoutThatSequence() {
        Fixture<T> fixture = fixture();
        for (int i = 1; i <= SPANS; i++) {
            fixture.advance(VersionId.of("v" + i), fixture.mixedSpan(i));
            Optional<String> complaint = fixture.cache().verify();
            assertTrue(complaint.isEmpty(),
                    "verify() reported a divergence at v" + i + ": " + complaint.orElse(""));
        }
    }

    /**
     * Ten spans delivered as one coalesced span must land the cache in the same place as ten delivered separately.
     * Followers coalesce bursts — version events are pointers, so ten commits arriving together produce one span —
     * and an implementation that assumes one operation per call breaks exactly there.
     */
    @Test
    void aCoalescedBurstEqualsTheSameSpansDeliveredOneAtATime() {
        Fixture<T> stepwise = fixture();
        Fixture<T> coalesced = fixture();

        // Both fixtures are driven with the SAME operations, generated once against the stepwise replica. The
        // element ids are deterministic and the two replicas start identical, so replaying stepwise's span on the
        // coalesced replica lands it in the same state — which the first assertion below checks before the
        // second one is allowed to mean anything.
        List<AbstractOperation> all = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            List<AbstractOperation> span = stepwise.mixedSpan(i);
            stepwise.advance(VersionId.of("v" + i), span);
            all.addAll(span);
        }
        coalesced.advance(VersionId.of("v10"), all);

        assertEquals(stepwise.cache().version(), coalesced.cache().version());
        assertProjectionsEqual(stepwise.derive(), coalesced.derive(),
                "the two replicas must agree first, or this test is measuring the fixture, not the cache");
        assertProjectionsEqual(stepwise.cache().projection(), coalesced.cache().projection(),
                "a coalesced burst must land in the same place as the same spans delivered one at a time");
    }

    // ---- the fixture --------------------------------------------------------------------------------------------

    private Fixture<T> fixture() {
        InMemoryProject replica = new InMemoryProject();
        for (int i = 0; i < SEED_ELEMENTS; i++) {
            InMemoryModelElement element =
                    new InMemoryModelElement(ModelElementId.fromString("e" + i), "Entry");
            element.setAttribute("name", "Name" + i);
            replica.addElement(element);
        }
        Function<Project, T> deriver = deriver();
        return new Fixture<>(replica, cacheOver(replica, deriver), deriver, this::settle);
    }

    /**
     * Holds the replica, the cache under test and the reference deriver, and keeps the two in the order the seam
     * specifies: <b>apply the span to the replica first, then notify the cache</b>. A fixture that notified first
     * would break every rebuilding implementation and would be testing the wrong contract.
     */
    private static final class Fixture<T> {
        private final InMemoryProject replica;
        private final ProjectionCache<T> cache;
        private final Function<Project, T> deriver;
        private final java.util.function.Consumer<ProjectionCache<T>> settle;
        private final Random random = new Random(20260827L); // fixed: a failure must be reproducible
        /** Target to referrer, so a deletion can remove the reference pointing at it before removing the element. */
        private final java.util.Map<ModelElementId, ModelElementId> inbound = new java.util.LinkedHashMap<>();
        private int created;

        Fixture(InMemoryProject replica, ProjectionCache<T> cache, Function<Project, T> deriver,
                java.util.function.Consumer<ProjectionCache<T>> settle) {
            this.replica = replica;
            this.cache = cache;
            this.deriver = deriver;
            this.settle = settle;
        }

        ProjectionCache<T> cache() {
            return cache;
        }

        T derive() {
            return deriver.apply(replica);
        }

        void advance(VersionId head, List<AbstractOperation> span) {
            for (AbstractOperation op : span) {
                op.apply(replica);
            }
            cache.onAdvanced(head, span);
            settle.accept(cache);
        }

        List<AbstractOperation> attributeSpan(int n) {
            List<AbstractOperation> ops = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                ModelElementId target = ModelElementId.fromString("e" + (i % SEED_ELEMENTS));
                ops.add(new AttributeOperation(target, "name",
                        replica.element(target).getAttribute("name"), "Renamed" + i));
            }
            return ops;
        }

        /**
         * A span mixing the operation families a real change package mixes: attribute edits, element creation,
         * reference adds and a deletion. Deterministic per {@code round} so a failure reproduces exactly.
         *
         * <p><b>The span is well-formed, and that is load-bearing.</b> A deletion is preceded by removes for the
         * references pointing at the doomed element, so no dangling reference is ever left behind. An earlier
         * version of this generator deleted without doing that, and the three layers then disagreed in three
         * different ways: the neutral replica kept the dangling id, {@code toResource} silently skipped it when
         * rebuilding, and {@code EcoreUtil.remove} left a detached {@code EObject} that the mapper then minted a
         * fresh UUID for. None of those is a projection bug — Vellum's merge reconciliation is what keeps
         * delete-vs-reference out of real change packages, so a contract that generates one is testing a case the
         * system never produces and cannot answer consistently.
         *
         * <p>Index-sensitive operations are emitted in the order that makes their indices valid: the removes come
         * first, computed against the pre-span state, before anything in this span shifts a list.
         */
        List<AbstractOperation> mixedSpan(int round) {
            List<AbstractOperation> ops = new ArrayList<>();

            // 1. Retire an earlier element, references first. Deletes are where stateful projections that track
            //    their own element tables tend to drift, which is why every third round has one.
            if (round % 3 == 0 && created > 1) {
                ModelElementId doomed = ModelElementId.fromString("new" + (created - 2));
                if (replica.contains(doomed)) {
                    ModelElementId referrer = inbound.remove(doomed);
                    if (referrer != null && replica.contains(referrer)) {
                        int index = replica.element(referrer).references("related").indexOf(doomed);
                        if (index >= 0) {
                            ops.add(new MultiReferenceOperation(referrer, "related", false, index,
                                    List.of(doomed)));
                        }
                    }
                    ops.add(new CreateDeleteOperation(replica.element(doomed).deepCopy(), true));
                }
            }

            // 2. Edit an attribute.
            ModelElementId edited = ModelElementId.fromString("e" + random.nextInt(SEED_ELEMENTS));
            ops.add(new AttributeOperation(edited, "name",
                    replica.element(edited).getAttribute("name"), "Round" + round));

            // 3. Create an element and 4. point something at it.
            InMemoryModelElement fresh =
                    new InMemoryModelElement(ModelElementId.fromString("new" + created++), "Entry");
            fresh.setAttribute("name", "Fresh" + round);
            ops.add(new CreateDeleteOperation(fresh, false));

            ModelElementId source = ModelElementId.fromString("e" + random.nextInt(SEED_ELEMENTS));
            ops.add(new MultiReferenceOperation(source, "related", true, 0, List.of(fresh.id())));
            inbound.put(fresh.id(), source);

            return ops;
        }
    }

    /**
     * A stable, value-equal summary of a whole neutral model: every element's id, type, attributes and non-empty
     * references, in id order. Value-equal and order-independent, so it is a usable default {@code T} for any
     * implementation that does not care to define its own.
     */
    static List<String> summarize(Project project) {
        List<String> lines = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            var element = project.element(id);
            StringBuilder line = new StringBuilder(id.toString()).append('|').append(element.type());
            new java.util.TreeMap<>(element.attributes())
                    .forEach((feature, value) -> line.append('|').append(feature).append('=').append(value));
            new java.util.TreeMap<>(element.allReferences()).forEach((feature, targets) -> {
                if (!targets.isEmpty()) {
                    line.append('|').append(feature).append("->").append(targets);
                }
            });
            lines.add(line.toString());
        }
        lines.sort(null);
        return lines;
    }
}
