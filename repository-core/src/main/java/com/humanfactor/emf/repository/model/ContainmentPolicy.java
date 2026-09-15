package com.humanfactor.emf.repository.model;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Which features hold <b>containment</b>: the parent→child edges that make a {@link Project} the "attributed
 * containment graph" its own javadoc calls it (spec §4.1), rather than a flat set of elements joined by
 * references.
 *
 * <h2>Why this exists</h2>
 * Containment was already in the tree three times before this interface, each site with its own definition and
 * no way to share one:
 *
 * <ul>
 *   <li>{@code ContainmentFragmentingStrategy} took an injected {@code Set<String>} of feature names;</li>
 *   <li>{@code TesseraPartitioningStrategy} derived that set from {@code EReference.isContainment()} — the
 *       authoritative answer — but welded it to partitioning, so nothing else could reach it;</li>
 *   <li>{@code JsonLdEditor.collectOwnedSubtree} reads ownership from data instead: a pair of reserved
 *       attributes on the child naming its owner and the feature it was embedded under.</li>
 * </ul>
 *
 * <p>This interface is the seam for the first two. It deliberately does <b>not</b> attempt to cover the third:
 * JSON-LD records ownership <i>per element</i>, so two elements under the same feature name can differ, and no
 * declaration keyed on feature names can express that. Folding it in would mean either weakening it to a
 * feature-name rule (changing what it collects) or widening this interface until it is a second model. Stated
 * here rather than papered over — it is the open question, not an oversight.
 *
 * <h2>The direction is a decision, and this is the half of it that is settled</h2>
 * Containment here is <b>parent→child</b>: {@code isContainment("chapters")} says a {@code Book}'s
 * {@code chapters} list holds elements the book owns. That matches Ecore, where
 * {@code EReference.isContainment()} is declared on the owning side and {@code eContainer()} is derived.
 *
 * <p>The reserved structure overlay runs the other way — a folder's child carries a {@code container} reference
 * naming its parent, which {@code SiblingUniquenessConstraint} reads. That is a genuinely different fact, not a
 * rendering of this one, and it is not modelled here because nothing in this change consults it. When a
 * consumer needs it, it should arrive as its own named accessor rather than by overloading {@link
 * #isContainment}, so the two directions cannot be confused at a call site.
 *
 * <h2>A predicate, not an enumeration</h2>
 * There is no {@code containmentFeatures()} returning the whole set. Call sites iterate the features an element
 * actually has and ask about each, which keeps a derived policy free to answer without being able to enumerate,
 * and gives the same answer as intersecting a declared set with the element's features. {@link #defaults()}
 * declares nothing — the conservative reading, under which a model has no containment at all, no delete
 * cascades and no containment invariants.
 *
 * <h2>What a consumer of this still has to get right</h2>
 * An element can carry an edge in three ways — a reference, a keyed map value, or a feature-map entry — which
 * is what {@code EveryEdgeBearingFeatureIsKnownTest} exists to say. The only consumer in this change
 * ({@code ContainmentFragmentingStrategy}) reads {@code references(feature)} alone, so containment held in a
 * map or a feature map is invisible to it. That predates this interface and is not changed by it; declaring a
 * policy does not make a walker complete, and a future consumer that promises "every contained child" has to
 * read all three.
 */
public interface ContainmentPolicy {

    /**
     * Whether {@code feature} holds elements its owner contains. Default for an undeclared feature is
     * {@code false} — a plain cross-reference, owning nothing.
     */
    boolean isContainment(String feature);

    /** The neutral policy: no feature is containment, so a model under it is flat. */
    static ContainmentPolicy defaults() {
        return of(Set.of());
    }

    /** A policy declaring exactly {@code features} as containment. */
    static ContainmentPolicy of(Set<String> features) {
        Set<String> containment = Set.copyOf(new LinkedHashSet<>(features));
        return containment::contains;
    }
}
