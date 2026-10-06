package com.humanfactor.emf.repository.model;

import java.util.ArrayList;
import java.util.List;

/**
 * What a metamodel loses when {@link ContainmentPolicy}'s name key collapses it — reported, rather than left for
 * a downstream suite to discover.
 *
 * <h2>Why this type exists</h2>
 * {@code ContainmentPolicy} keys on a feature <b>name</b>, while Ecore and Rubric both declare containment per
 * reference per class. The collapse is deliberately toward <b>owning</b> — a name that is containment anywhere is
 * containment everywhere — because that is the fail-safe direction for a delete closure, where the opposite error
 * strands a child silently. Both bindings say so in their own javadoc, independently.
 *
 * <p>It is not fail-safe for <em>partitioning</em>, and that is the finding
 * (<a href="../../../../../../../../docs/adr/0018-containment-keyed-per-owning-type.md">ADR 0018</a> §3): two
 * collapses run in opposite directions, each correct for its own consumer, and they do not compose. A downstream
 * embedder gave one class a plain cross-reference whose name was already containment on another class, and every
 * target became a member of two partitions — 900 duplicated elements, found by its partitioning suite rather
 * than by anything here.
 *
 * <p>The cost landed as a <b>rename in somebody else's domain metamodel</b>, and the guard that now prevents it
 * lives in that one embedder, leaving every other client unguarded. This type moves the detection into the
 * library, which is ADR 0018 phase 1.
 *
 * <h2>Why a value and not a thrown exception or a logged warning</h2>
 * <b>Not an exception</b>, because refusing the metamodel is the rename this ADR argues against: the library
 * would be imposing its internal key as an authoring constraint, which is the objection, not the fix. Phase 2
 * gives the metamodel owner an explicit opt-out; until then a dangerous collapse is a thing to be told about,
 * not blocked on.
 *
 * <p><b>Not a log line either</b>, which is the tempting middle. A warning emitted on every derivation is a
 * warning nobody reads: this repository shipped five bnd {@code Unused Import-Package} warnings on every single
 * build for months, and what finally surfaced them was an IDE, not a person reading build output. So the report
 * is a value a caller can assert on — {@code collapse(metamodels).dangerous().isEmpty()} in a client's own suite
 * — and the bindings' tests here assert that the audit itself works.
 *
 * <h2>Dangerous versus tolerated</h2>
 * Not every reused name is a problem, and the distinction is computable from the metamodel alone, with no
 * project data (ADR 0018 §5-D). An over-owned cross-reference duplicates an element only when that element is
 * <em>already</em> inside some other aggregate; if its type is never the target of real containment, its
 * instances sit at the project root and over-owning moves them into one partition rather than two.
 *
 * <p>So a collision is <b>dangerous</b> when the cross-reference's target type — or any subtype of it, since the
 * reference may hold any of them — is reachable by real containment somewhere in the metamodel. The embedder's
 * own history is the evidence that this discrimination is the right one: five names were already used for both a
 * containment and a cross-reference with a green suite, and the sixth broke it.
 */
public record ContainmentCollapse(List<Collision> collisions) {

    public ContainmentCollapse(List<Collision> collisions) {
        this.collisions = List.copyOf(collisions);
    }

    /**
     * One feature name that is containment on one class and a plain cross-reference on another.
     *
     * @param feature the name both declarations share, and therefore the key the policy collapses them onto
     * @param containmentOwner a class declaring {@code feature} as containment
     * @param crossReferenceOwner a class declaring {@code feature} as a plain cross-reference
     * @param crossReferenceTarget the type that cross-reference points at
     * @param pointsIntoAnotherAggregate whether {@code crossReferenceTarget}, or a subtype of it, is reachable by
     *        real containment elsewhere — the §5-D refinement, and the difference between a duplicated element
     *        and a harmless reuse
     */
    public record Collision(String feature, String containmentOwner, String crossReferenceOwner,
                            String crossReferenceTarget, boolean pointsIntoAnotherAggregate) {
    }

    /** No name is used both ways, so the collapse loses nothing in this metamodel. */
    public static ContainmentCollapse none() {
        return new ContainmentCollapse(List.of());
    }

    /**
     * The collisions that will duplicate an element across partitions. The ones worth acting on.
     *
     * <p>Written as a loop rather than a stream on purpose: this class sits in {@code repository-core}, which is
     * copied wholesale into the J2CL browser build, and {@code Stream}'s Java 16 list collector is — absent from J2CL's
     * emulation, invisible to {@code mvn verify}, and reported as three red gate workflows blaming a stale
     * bundle. {@code BrowserSourceClosureTest} caught exactly that here. the joining collector would have
     * been legal but is used by nothing else in this module, so a plain loop asserts nothing about the
     * emulation's coverage.
     */
    public List<Collision> dangerous() {
        List<Collision> dangerous = new ArrayList<>();
        for (Collision collision : collisions) {
            if (collision.pointsIntoAnotherAggregate()) {
                dangerous.add(collision);
            }
        }
        return List.copyOf(dangerous);
    }

    /**
     * Collisions whose cross-reference target is never contained elsewhere.
     *
     * <p>Reported rather than dropped, because they are not nothing: over-owning still moves such an element out
     * of the project root and into its referrer's partition, which changes partitioning without duplicating
     * anything. They are the cases a metamodel can carry indefinitely without a suite noticing.
     */
    public List<Collision> tolerated() {
        List<Collision> tolerated = new ArrayList<>();
        for (Collision collision : collisions) {
            if (!collision.pointsIntoAnotherAggregate()) {
                tolerated.add(collision);
            }
        }
        return List.copyOf(tolerated);
    }

    /** Whether the collapse found nothing at all — neither dangerous nor tolerated. */
    public boolean isEmpty() {
        return collisions.isEmpty();
    }

    /**
     * The dangerous collisions as a message naming each one and what it will do.
     *
     * <p>Written for an assertion failure in a client's suite, which is where this is meant to be read — so it
     * names the two declarations, the shared name and the consequence, rather than saying "collision".
     */
    public String explain() {
        List<Collision> bad = dangerous();
        if (bad.isEmpty()) {
            return "no feature name is both containment and a cross-reference into another aggregate";
        }
        StringBuilder message = new StringBuilder("a name-keyed containment policy cannot separate these, and "
                + "the collapse is toward owning:");
        for (Collision collision : bad) {
            message.append("\n  '").append(collision.feature())
                    .append("' is containment on ").append(collision.containmentOwner())
                    .append(" and a cross-reference on ").append(collision.crossReferenceOwner())
                    .append(" pointing at ").append(collision.crossReferenceTarget())
                    .append(", which is itself contained elsewhere -- so every ")
                    .append(collision.crossReferenceTarget())
                    .append(" reached that way joins a second partition");
        }
        return message.toString();
    }

    /** Collects collisions while a binding walks its metamodel. Not thread-safe; one per derivation. */
    public static final class Builder {

        private final List<Collision> found = new ArrayList<>();

        public Builder add(String feature, String containmentOwner, String crossReferenceOwner,
                           String crossReferenceTarget, boolean pointsIntoAnotherAggregate) {
            found.add(new Collision(feature, containmentOwner, crossReferenceOwner, crossReferenceTarget,
                    pointsIntoAnotherAggregate));
            return this;
        }

        public ContainmentCollapse build() {
            return new ContainmentCollapse(found);
        }
    }
}
