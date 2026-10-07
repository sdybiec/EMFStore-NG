package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Clazz;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.FeatureMap;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Member;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.ContainmentCollapse;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Derives a {@link ContainmentPolicy} from a {@link Rubric} — {@code "containment": true} on a reference, and on a
 * feature-map member, which is where the grammar puts ownership for mixed content.
 *
 * <p>The Ecore counterpart is {@code EcoreContainmentPolicy}, and the two answer the same question from the two
 * metamodel languages this kit binds. Rubric is the easier case of the two: the policy keys on a feature
 * <b>name</b> and a Rubric feature <em>is</em> named, so nothing has to be approximated — unlike generic JSON-LD,
 * which records ownership per element and therefore cannot answer at all.
 *
 * <h2>Both structures, because the grammar uses both</h2>
 * A {@code ref} feature with {@code containment} is the obvious one. The other is a {@code featureMap} whose
 * members include a containment {@code ref} or a {@code wildcard} — open content <em>is</em> containment, which the
 * grammar note states and {@code RubricProjectLift} implements by grafting the child in. The feature-map case is
 * the one a reader skips, and skipping it is not harmless: the map feature's name is what a delete cascade and the
 * containment invariants key on, so a policy that omitted it would call a paragraph's mixed content a set of
 * cross-references and leave its bold runs behind. That defect had to be fixed in {@code JsonLdEditor.remove} for
 * exactly this reason, and deriving the policy without the feature-map branch would reintroduce it one layer up.
 *
 * <h2>Per name, not per class — the same lossy collapse, in the same direction</h2>
 * Two classes may declare the same feature name and disagree about containment. As in Ecore, the collapse is in
 * the <b>owning</b> direction: a name that is containment anywhere is containment everywhere. That is the safe
 * side for every consumer — treating an edge as owned keeps a child inside its parent's delete closure, where the
 * opposite error strands it silently. The cost is that a metamodel reusing one name for both a containment and a
 * cross-reference gets the cross-reference treated as owned.
 */
public final class RubricContainmentPolicy {

    private RubricContainmentPolicy() {
    }

    /**
     * A policy over {@code rubric}, precise per owning class (ADR 0018 phase 3).
     *
     * <p>Built from {@link #pairsOf}, so the same object answers the precise question where a caller has an
     * element and the collapsed one where it does not.
     */
    public static ContainmentPolicy of(Rubric rubric) {
        return ContainmentPolicy.of(pairsOf(rubric));
    }


    /**
     * Audits what {@link #of(Rubric)}'s collapse loses — the Rubric half of ADR 0018 phase 1, answering the same
     * question as {@code EcoreContainmentPolicy.collapse} from the other metamodel language.
     *
     * <p>Both bindings had to grow this, and independently: ADR 0018 §4 records that the lossy collapse is a
     * property of the <em>seam</em> rather than of the Ecore binding, and this method is that claim made
     * operational. A client binding Rubric gets the same warning a client binding Ecore does.
     *
     * <p>A collision is dangerous when the cross-reference's target class, or any class deriving from it, is the
     * object of real containment somewhere — then the collapse pulls an already-owned element into a second
     * partition. Where the target is never contained, its instances live at the project root and over-owning
     * moves them into one partition rather than duplicating them.
     *
     * <p>Rubric states inheritance as {@code superTypes} names rather than as resolved classes, so derivation is
     * walked transitively here. A cycle in that graph would hang a naive walk, so the walk is seen-guarded —
     * Rubric is parsed from JSON and nothing upstream promises the hierarchy is acyclic.
     */
    public static ContainmentCollapse collapse(Rubric rubric) {
        Map<String, Clazz> classes = rubric.classes();

        Map<String, String> containmentOwnerByName = new LinkedHashMap<>();
        List<String> containmentTargets = new ArrayList<>();
        for (Clazz clazz : classes.values()) {
            for (Feature feature : clazz.features().values()) {
                if (!holdsChildren(feature)) {
                    continue;
                }
                // Asked through the very predicate `of` uses, so the audit cannot see a different set of
                // containment names than the policy does. The first draft asked `ownedTargets` instead and a
                // wildcard-only feature map -- containment with no named target -- registered no owner at all:
                // the policy collapsed the name while the audit reported no collision for it. That divergence
                // between the collapse and the report about the collapse is the one defect this file must not
                // have, and it was a live one until a wildcard fixture failed.
                containmentOwnerByName.putIfAbsent(feature.name(), clazz.name());
                containmentTargets.addAll(ownedTargets(feature));
            }
        }

        ContainmentCollapse.Builder collapse = new ContainmentCollapse.Builder();
        Set<String> acknowledgementsUsed = new LinkedHashSet<>();
        for (Clazz clazz : classes.values()) {
            for (Feature feature : clazz.features().values()) {
                if (!(feature instanceof Reference reference) || reference.containment()) {
                    continue; // a containment ref is not a collision, and an attribute holds no elements
                }
                String owner = containmentOwnerByName.get(feature.name());
                if (owner == null) {
                    continue;
                }
                if (reference.collapseAcknowledged()) {
                    acknowledgementsUsed.add(clazz.name() + "." + feature.name());
                }
                collapse.add(feature.name(), owner, clazz.name(), reference.type(),
                        ownedElsewhere(reference.type(), containmentTargets, classes),
                        reference.collapseAcknowledged());
            }
        }

        // An opt-out that suppressed nothing: dead weight today, and a standing permission the moment the name
        // is reused again. The Ecore binding reports the same thing for the same reason.
        for (Clazz clazz : classes.values()) {
            for (Feature feature : clazz.features().values()) {
                if (feature instanceof Reference reference && reference.collapseAcknowledged()
                        && !acknowledgementsUsed.contains(clazz.name() + "." + feature.name())) {
                    collapse.stale(clazz.name() + "." + feature.name());
                }
            }
        }
        return collapse.build();
    }

    /**
     * The classes a feature owns <em>by name</em>, which is a narrower question than whether it owns anything.
     *
     * <p>A wildcard feature map owns open content whose class is unnamed, so it is containment with an empty
     * target list. Keeping these two questions apart is what lets the audit report such a collision while making
     * no claim about which aggregate it points into.
     */
    private static List<String> ownedTargets(Feature feature) {
        if (feature instanceof Reference reference) {
            return reference.containment() ? List.of(reference.type()) : List.of();
        }
        if (feature instanceof FeatureMap map) {
            List<String> owned = new ArrayList<>();
            for (Member member : map.members().values()) {
                if (member instanceof Member.Ref ref && ref.containment()) {
                    owned.add(ref.type());
                }
                // A wildcard owns open content whose class is not named, so it contributes no target here. The
                // feature is still containment for the policy -- holdsChildren says so -- but a collision against
                // an unnamed class cannot be judged, and guessing would invent a verdict.
            }
            return owned;
        }
        return List.of();
    }

    /** Whether the target class, or anything deriving from it, is contained somewhere. */
    private static boolean ownedElsewhere(String target, List<String> containmentTargets, Map<String, Clazz> classes) {
        for (String candidate : classes.keySet()) {
            if (!target.equals(candidate) && !derivesFrom(candidate, target, classes)) {
                continue; // not something a reference typed `target` can hold
            }
            for (String contained : containmentTargets) {
                if (contained.equals(candidate) || derivesFrom(candidate, contained, classes)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether {@code candidate} transitively lists {@code ancestor} among its supertypes. */
    private static boolean derivesFrom(String candidate, String ancestor, Map<String, Clazz> classes) {
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(candidate);
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) {
                continue; // a cycle in a parsed hierarchy must not hang the audit
            }
            Clazz clazz = classes.get(name);
            if (clazz == null) {
                continue;
            }
            for (String superType : clazz.superTypes()) {
                if (superType.equals(ancestor)) {
                    return true;
                }
                queue.add(superType);
            }
        }
        return false;
    }


    /**
     * The derivation as <b>{@code Class.feature} pairs</b> — the Rubric half of phase 3 (ADR 0018 §5-B).
     *
     * <h2>Inheritance has to be walked here, and Ecore gets it for free</h2>
     * {@code EcoreContainmentPolicy.pairsOf} reads {@code getEAllReferences()}, which already includes a
     * supertype's references on every subclass. {@code Rubric.Clazz.features()} is explicitly "its own (not
     * inherited) features", so the same vocabulary needs the supertype walk written out — otherwise containment
     * declared on a base class would produce a pair for the base and none for the concrete classes that are
     * what {@code type()} actually reports, and every such edge would read as a cross-reference. That is the
     * fail-open direction, from an omission that compiles.
     *
     * <h2>Concrete classes only</h2>
     * A pair is matched against an instance's class name, so an abstract class can never match one and a pair
     * naming it is dead weight. The concrete subclasses carry the inherited declaration instead.
     */
    public static Set<String> pairsOf(Rubric rubric) {
        Map<String, Clazz> classes = rubric.classes();
        Set<String> pairs = new LinkedHashSet<>();
        for (Clazz clazz : classes.values()) {
            if (clazz.isAbstract()) {
                continue;
            }
            for (Feature feature : allFeatures(clazz, classes)) {
                if (holdsChildren(feature)) {
                    pairs.add(clazz.name() + "." + feature.name());
                }
            }
        }
        return pairs;
    }

    /**
     * Every feature {@code clazz} has, its own and its ancestors', nearest declaration winning.
     *
     * <p>Seen-guarded and breadth-first for the same reason {@link #derivesFrom} is: Rubric is parsed from JSON
     * and nothing upstream promises the hierarchy is acyclic.
     *
     * <p><b>Nearest-wins is belt-and-braces, not a rule this grammar needs.</b> {@code putIfAbsent} would
     * matter if a subclass could redeclare an inherited feature and flip {@code containment} — and
     * {@code RubricParser} <em>refuses</em> that document ({@code noRedeclaredInheritedFeature}), so there is
     * at most one declaration per name on any chain. Said plainly because the obvious justification for the
     * ordering is one the grammar makes false, and a reader who assumed otherwise would be reasoning about a
     * metamodel Rubric cannot express. EMF does permit the redeclaration, which is one way the two bindings are
     * not symmetric; there {@code getEAllReferences()} resolves it by EMF's rules rather than by this walk.
     */
    private static Collection<Feature> allFeatures(Clazz clazz, Map<String, Clazz> classes) {
        Map<String, Feature> byName = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(clazz.name());
        while (!queue.isEmpty()) {
            String name = queue.poll();
            if (!seen.add(name)) {
                continue;
            }
            Clazz current = classes.get(name);
            if (current == null) {
                continue;
            }
            current.features().forEach(byName::putIfAbsent); // nearest declaration wins
            queue.addAll(current.superTypes());
        }
        return byName.values();
    }

    /** Whether this feature owns what it points at, across both structures that can. */
    private static boolean holdsChildren(Feature feature) {
        if (feature instanceof Reference reference) {
            return reference.containment();
        }
        if (feature instanceof FeatureMap map) {
            for (Member member : map.members().values()) {
                // A wildcard admits open content, and open content is contained by the map that holds it.
                if (member instanceof Member.Wildcard
                        || (member instanceof Member.Ref ref && ref.containment())) {
                    return true;
                }
            }
        }
        return false; // an attribute holds datatypes, and a non-containment ref points without owning
    }
}
