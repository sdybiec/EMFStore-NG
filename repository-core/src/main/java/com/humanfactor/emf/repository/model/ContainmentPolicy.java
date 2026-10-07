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
     * Whether {@code feature} holds elements its owner contains, <b>with no owning type known</b> — the
     * collapsed question.
     *
     * <p>Default for an undeclared feature is {@code false}: a plain cross-reference, owning nothing. For a
     * feature some type declares as containment, this answers {@code true} however many other types declare it
     * as a cross-reference, because a question with no type in it cannot distinguish them. That is the collapse
     * ADR 0018 is about, kept here deliberately as the degraded answer (ADR 0018 §6.5) rather than removed.
     */
    boolean isContainment(String feature);

    /**
     * Whether {@code type}'s {@code feature} holds elements it contains — the precise question (ADR 0018 §5-B).
     *
     * <h2>Why this is a default and not a second abstract method</h2>
     * Every policy that existed before this method answers the collapsed question and cannot do better: a
     * lambda over a name set, an operator's comma-separated config line, a test's hand-written predicate. Making
     * the pair form abstract would have broken all of them and forced each to invent an answer. As a default
     * delegating to {@link #isContainment(String)}, an old policy keeps its exact previous behaviour and a
     * derived one overrides to be precise — so a call site can ask the better question today without waiting
     * for every implementation to catch up.
     *
     * <h2>A null type falls back on purpose, and that direction is deliberate</h2>
     * {@code ModelElement.type()} "may be null in metamodel-agnostic tests", and an exact {@code (type, feature)}
     * match against a null type would answer <em>not containment</em> — the <b>unsafe</b> direction, which
     * strands a child outside its parent's delete closure. ADR 0018 §5-B names this as the trap, so the
     * fallback is written here rather than arrived at: no type means the collapsed question, which over-owns,
     * which is the direction every consumer of this policy is safe in.
     */
    default boolean isContainment(String type, String feature) {
        return isContainment(feature); // no type-awareness in this policy: the collapsed answer is the safe one
    }

    /** The neutral policy: no feature is containment, so a model under it is flat. */
    static ContainmentPolicy defaults() {
        return of(Set.of());
    }

    /**
     * A policy declaring exactly {@code declarations} as containment, each either a bare {@code feature} or a
     * qualified {@code Type.feature} pair (ADR 0018 §5-B).
     *
     * <h2>Both spellings, because both arrive</h2>
     * A published policy is derived from a metamodel and can be precise; an operator's
     * {@code vellum.soft-conflicts.containment-features} line is hand-written and cannot. The server must keep
     * answering for both without learning anything about metamodels — "the server stays dumb" is §5-B's stated
     * property, and this is it: exact string matching over a flat set, with no parsing beyond a dot.
     *
     * <h2>Per feature, pairs win — which is what keeps precision from being undone</h2>
     * The resolution order is the part worth getting right. Asked about {@code (Recording, audioContents)}:
     *
     * <ol>
     *   <li>{@code Recording.audioContents} present ⇒ containment;</li>
     *   <li>otherwise, if <em>any</em> {@code X.audioContents} is present, the set has a precise vocabulary for
     *       this feature and {@code Recording} is not in it ⇒ <b>not</b> containment. This is the whole point of
     *       phase 3: silence in a precise vocabulary is an answer;</li>
     *   <li>otherwise the bare name {@code audioContents}, which is the coarse answer for a feature nothing has
     *       qualified.</li>
     * </ol>
     *
     * <p>Step 2 is why a policy must not publish both spellings of the same feature. A bare entry beside the
     * pairs would match every type and restore exactly the collapse the pairs exist to remove.
     */
    static ContainmentPolicy of(Set<String> declarations) {
        Set<String> declared = Set.copyOf(new LinkedHashSet<>(declarations));
        Set<String> qualifiedFeatures = new LinkedHashSet<>();
        for (String declaration : declared) {
            int dot = declaration.lastIndexOf('.');
            if (dot > 0 && dot < declaration.length() - 1) {
                qualifiedFeatures.add(declaration.substring(dot + 1));
            }
        }
        Set<String> qualified = Set.copyOf(qualifiedFeatures);
        return new ContainmentPolicy() {

            @Override
            public boolean isContainment(String feature) {
                return declared.contains(feature) || qualified.contains(feature);
            }

            @Override
            public boolean isContainment(String type, String feature) {
                if (type == null) {
                    return isContainment(feature); // see the interface note: the collapse is the safe answer
                }
                if (declared.contains(type + "." + feature)) {
                    return true;
                }
                if (qualified.contains(feature)) {
                    return false; // a precise vocabulary exists for this feature and does not name this type
                }
                return declared.contains(feature);
            }
        };
    }
}
