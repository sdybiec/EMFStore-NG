package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ContainmentCollapse;
import com.humanfactor.emf.repository.model.ContainmentPolicy;

import org.eclipse.emf.ecore.EAnnotation;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Derives a {@link ContainmentPolicy} from Ecore metamodels — {@code EReference.isContainment()}, which is the
 * authoritative answer to the question the policy asks.
 *
 * <p>This scan already existed, inside {@code TesseraPartitioningStrategy}, where it was welded to the
 * fragmenting decision and could not be reached by anything else. Nothing about deriving containment from a
 * metamodel is specific to partitioning, so it was lifted out as a value the whole JVM side can share; the
 * adapter now asks for it like any other caller.
 *
 * <p><b>It then moved a second time, and the reason is worth keeping.</b> It was lifted into
 * {@code repository-emf}, which is the server-side EMF facade — and {@code repository-emf} <em>depends on</em>
 * {@code repository-clientkit-emf}, so the one consumer that most needed it, {@link EmfMetamodelBinding}, was on
 * the wrong side of a Maven cycle and could not import it. "A value the whole JVM side can share" was true of the
 * intent and false of the address. Deriving it a second time inside the binding was the alternative, and a second
 * implementation of a rule this delicate — see the collapse note below — is exactly what lifting it was for.
 * Here, both the binding and the partitioning adapter reach it.
 *
 * <p><b>Per name, not per reference — and that is lossy.</b> The engine is metamodel-agnostic and keys on
 * feature <i>names</i>, while Ecore declares containment per {@link EReference} on a particular
 * {@link EClass}. Two classes may declare the same reference name and disagree about containment. The
 * collapse here is deliberately in the <b>owning</b> direction: a name that is containment anywhere is
 * containment everywhere. That is the safe side for every consumer this policy has — treating an edge as owned
 * keeps it inside its parent's partition and, later, inside its parent's delete closure, where the opposite
 * error would silently strand a child. It is not free: a metamodel that reuses one name for both a containment
 * and a cross-reference gets the cross-reference treated as owned. {@code TesseraMetamodelScanTest} pins the
 * matching collapse on the fragmenting side, which runs the other way for the same reason — disjointness.
 *
 * <p>Non-{@link EClass} classifiers (an {@code EEnum}, a datatype) carry no references and are stepped over.
 */
public final class EcoreContainmentPolicy {

    private EcoreContainmentPolicy() {
    }

    /** The containment feature names declared anywhere in {@code metamodels}. */
    public static ContainmentPolicy of(EPackage... metamodels) {
        return of(List.of(metamodels));
    }

    /**
     * A policy over {@code metamodels}, precise per owning type (ADR 0018 phase 3).
     *
     * <p>Built from {@link #pairsOf} rather than {@link #featuresOf}, so a client asking
     * {@code isContainment(type, feature)} gets the per-declaration answer, and a client asking the one-argument
     * form still gets the collapse. That is the whole upgrade: the same object answers both questions, and the
     * better one is available wherever the caller has an element in hand.
     */
    public static ContainmentPolicy of(List<EPackage> metamodels) {
        return ContainmentPolicy.of(pairsOf(metamodels));
    }

    /**
     * The same derivation as {@link #of(List)}, handed back as the <b>set</b> rather than as a predicate — so it
     * can be published to a server at share time (spec §8.5).
     *
     * <h2>Why this does not contradict ContainmentPolicy being a predicate</h2>
     * {@code ContainmentPolicy} deliberately has no {@code containmentFeatures()}, so that a derived policy is
     * free to answer without being able to enumerate. That is a constraint on the <em>interface</em>, and this is
     * not the interface: it is the one derivation that reads {@code EReference.isContainment()} and therefore
     * does know the whole set. Exposing it here keeps the predicate's contract intact while letting the one
     * caller that needs an enumeration — the client publishing its policy — have it without re-deriving.
     *
     * <p>The server cannot compute this for itself: it stores metamodels as opaque {@code .ecore} bytes so that
     * only this module depends on EMF.
     */
    public static Set<String> featuresOf(List<EPackage> metamodels) {
        Set<String> containment = new LinkedHashSet<>();
        for (EPackage metamodel : metamodels) {
            for (EClassifier classifier : metamodel.getEClassifiers()) {
                if (!(classifier instanceof EClass eClass)) {
                    continue;
                }
                for (EReference reference : eClass.getEAllReferences()) {
                    if (reference.isContainment()) {
                        containment.add(reference.getName());
                    }
                }
            }
        }
        return containment;
    }

    /** {@link #featuresOf(List)} for a single metamodel. */
    public static Set<String> featuresOf(EPackage... metamodels) {
        return featuresOf(List.of(metamodels));
    }


    /**
     * Audits what {@link #of(List)}'s collapse loses: every name declared as containment on one class and as a
     * plain cross-reference on another, each marked with whether it will duplicate an element (ADR 0018 phase 1).
     *
     * <h2>What makes one dangerous, computed without any project data</h2>
     * The collapse treats the cross-reference as owning. That duplicates its target only if the target is
     * <em>already</em> owned somewhere else — then two roots reach the same element through containment and the
     * partitions overlap, which is exactly the 900-duplicate failure ADR 0018 §1 records. If the target type is
     * never the object of real containment, its instances sit at the project root and over-owning moves them into
     * one partition instead of two: a changed partitioning, not a broken one.
     *
     * <p>So the test is whether the cross-reference's target type, <b>or any subtype of it</b>, is reachable by
     * real containment. The subtype half matters and is easy to miss: a reference typed {@code Item} may hold an
     * {@code AudioContent}, and it is {@code AudioContent} that some {@code ReleaseTrack} contains. Testing only
     * the declared type would call that collision tolerated and miss the one shape this audit exists for.
     *
     * <h2>What it does not do</h2>
     * It does not refuse the metamodel, and it does not log. Refusing is the rename ADR 0018 argues against —
     * the library imposing its key as an authoring constraint — and phase 2 is where the metamodel owner gets an
     * opt-out to reach for. The report is a value so a client can assert on it; see {@link ContainmentCollapse}
     * for why a per-derivation warning was rejected.
     *
     * <p>It reads {@code getEAllReferences()}, so a containment reference inherited from a supertype counts as
     * declared on every concrete subclass — the same enumeration {@link #featuresOf(List)} uses, so the audit and
     * the policy cannot disagree about what the collapse saw.
     */
    public static ContainmentCollapse collapse(List<EPackage> metamodels) {
        List<EClass> classes = new ArrayList<>();
        for (EPackage metamodel : metamodels) {
            for (EClassifier classifier : metamodel.getEClassifiers()) {
                if (classifier instanceof EClass eClass) {
                    classes.add(eClass);
                }
            }
        }

        // One containment declaration per name is enough to name in a report; the first is as good as any.
        Map<String, String> containmentOwnerByName = new LinkedHashMap<>();
        List<EClass> containmentTargets = new ArrayList<>();
        for (EClass eClass : classes) {
            for (EReference reference : eClass.getEAllReferences()) {
                if (reference.isContainment()) {
                    containmentOwnerByName.putIfAbsent(reference.getName(), eClass.getName());
                    containmentTargets.add(reference.getEReferenceType());
                }
            }
        }

        ContainmentCollapse.Builder collapse = new ContainmentCollapse.Builder();
        Set<String> reported = new LinkedHashSet<>();
        Set<String> acknowledgementsUsed = new LinkedHashSet<>();
        for (EClass eClass : classes) {
            for (EReference reference : eClass.getEAllReferences()) {
                if (reference.isContainment()) {
                    continue;
                }
                String owner = containmentOwnerByName.get(reference.getName());
                if (owner == null || !reported.add(eClass.getName() + "#" + reference.getName())) {
                    continue;
                }
                EClass target = reference.getEReferenceType();
                boolean acknowledged = collapseAcknowledged(reference);
                if (acknowledged) {
                    acknowledgementsUsed.add(eClass.getName() + "." + reference.getName());
                }
                collapse.add(reference.getName(), owner, eClass.getName(), target.getName(),
                        ownedElsewhere(target, containmentTargets, classes), acknowledged);
            }
        }

        // An opt-out that suppressed nothing is dead weight, and silently becomes a standing permission if the
        // name is reused again later. Reported rather than ignored.
        for (EClass eClass : classes) {
            for (EReference reference : eClass.getEAllReferences()) {
                if (!collapseAcknowledged(reference)) {
                    continue;
                }
                String declaration = eClass.getName() + "." + reference.getName();
                if (!acknowledgementsUsed.contains(declaration)) {
                    collapse.stale(declaration);
                }
            }
        }
        return collapse.build();
    }


    /**
     * The annotation source a metamodel owner writes the opt-out under (ADR 0018 §5-E, phase 2).
     *
     * <p>Namespaced to this project rather than reusing a Tessera or EMF source, because it is this library's
     * key that the declaration is about: a reader finding it on a reference should be able to tell whose
     * collapse is being acknowledged.
     */
    public static final String COLLAPSE_ANNOTATION = "http://humanfactor.com/vellum/containment/1";

    /** The detail key, and the one value that means anything: {@code collapse="no"}. */
    public static final String COLLAPSE_DETAIL = "collapse";

    /**
     * Whether this reference carries the owner's declaration that collapsing it onto its name is acceptable.
     *
     * <h2>On the cross-reference, not on the containment declaration</h2>
     * The collapse mis-treats the <em>cross-reference</em> — that is the edge wrongly walked as owning, and the
     * one phase 1's report names. So that is where the acknowledgement belongs: next to the feature it is about,
     * which is §5-E's whole argument for a declaration over a downstream test.
     *
     * <p>Putting it on the containment side was the alternative and is worse in a way worth recording: one
     * containment declaration can be collapsed with any number of cross-references, so an annotation there
     * would acknowledge collisions its author had never seen, including ones added later by someone else.
     *
     * <p><b>More precise than §5-E assumed.</b> That section expects the exception to be "itself name-keyed",
     * and an {@code EAnnotation} on an {@link EReference} is per declaration — so an acknowledgement cannot leak
     * to another class that happens to reuse the name. The looser form §5-E describes would have been expressive
     * only by the owner's assertion; this one is checkable, and the stale-opt-out report above checks it.
     *
     * <p>Only the exact value {@code "no"} counts. Anything else — {@code "false"}, {@code "No"}, an empty
     * detail — is not an acknowledgement, because a declaration this consequential should not be satisfied by a
     * near miss, and a typo that silences a hazard is the failure mode §5-E calls failing open.
     */
    public static boolean collapseAcknowledged(EReference reference) {
        EAnnotation annotation = reference.getEAnnotation(COLLAPSE_ANNOTATION);
        return annotation != null && "no".equals(annotation.getDetails().get(COLLAPSE_DETAIL));
    }

    /** {@link #collapse(List)} for metamodels passed directly. */
    public static ContainmentCollapse collapse(EPackage... metamodels) {
        return collapse(List.of(metamodels));
    }

    /**
     * Whether anything this reference could hold is contained somewhere.
     *
     * <p>Asked over the subtypes rather than the declared type alone, for the reason the method above gives: the
     * reference's static type may be a supertype of the class that is actually owned.
     */
    private static boolean ownedElsewhere(EClass target, List<EClass> containmentTargets, List<EClass> classes) {
        for (EClass candidate : classes) {
            if (!target.isSuperTypeOf(candidate)) {
                continue; // not something this reference can hold
            }
            for (EClass contained : containmentTargets) {
                if (contained.isSuperTypeOf(candidate)) {
                    return true;
                }
            }
        }
        return false;
    }


    /**
     * The derivation as <b>{@code Type.feature} pairs</b>, expanded over the types that can actually occur —
     * phase 3's precise vocabulary (ADR 0018 §5-B).
     *
     * <h2>Concrete classes only, and why that is the right population</h2>
     * A pair is matched against {@code ModelElement.type()}, which is an instance's {@code eClass().getName()}.
     * An abstract class is never an instance's type, so a pair naming one could never match and would be dead
     * weight in a set this section already calls large. Inherited containment is not lost by skipping it:
     * {@code getEAllReferences()} enumerates a supertype's references on every subclass, so the containment
     * declared once on an abstract base appears as a pair for each concrete class that can hold it — which is
     * exactly the set of types that can appear in {@code type()}.
     *
     * <h2>What this gives up, stated rather than discovered</h2>
     * The set grows from one entry per name to one per declaring type, which §5-B costs honestly: a metamodel
     * of ~40 containment names becomes a few hundred pairs. Trivial as a {@code Set<String>}, and no longer
     * writable by hand — so the precise form comes from publishing only, and the interchangeability with
     * {@code vellum.soft-conflicts.containment-features} that {@link #published} used to have is partly given
     * up. The operator line keeps working and keeps collapsing.
     *
     * <p>{@code type()} is a bare class name, so two packages that both declare {@code Track} still collide.
     * §5-B weighs that and declines to fix it: closing it means {@code nsURI#Class.feature}, which changes
     * {@code type()}'s contract and with it the wire format, the type-based ACL and sibling uniqueness. The
     * within-metamodel case is the one that occurs.
     */
    public static Set<String> pairsOf(List<EPackage> metamodels) {
        Set<String> pairs = new LinkedHashSet<>();
        for (EPackage metamodel : metamodels) {
            for (EClassifier classifier : metamodel.getEClassifiers()) {
                if (!(classifier instanceof EClass eClass) || eClass.isAbstract() || eClass.isInterface()) {
                    continue; // never an instance's type(), so a pair for it could not match
                }
                for (EReference reference : eClass.getEAllReferences()) {
                    if (reference.isContainment()) {
                        pairs.add(eClass.getName() + "." + reference.getName());
                    }
                }
            }
        }
        return pairs;
    }

    /** {@link #pairsOf(List)} for metamodels passed directly. */
    public static Set<String> pairsOf(EPackage... metamodels) {
        return pairsOf(List.of(metamodels));
    }

    /**
     * The published form of {@link #featuresOf}: comma-separated, which is exactly the syntax
     * {@code vellum.soft-conflicts.containment-features} uses — so a published policy and an operator-declared
     * one are interchangeable, and the configured set can remain a fallback rather than a second format.
     */
    public static String published(EPackage... metamodels) {
        return String.join(",", pairsOf(metamodels));
    }
}
