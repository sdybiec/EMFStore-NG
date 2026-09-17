package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.ContainmentPolicy;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;

import java.util.LinkedHashSet;
import java.util.List;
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

    /** The containment feature names declared anywhere in {@code metamodels}. */
    public static ContainmentPolicy of(List<EPackage> metamodels) {
        return ContainmentPolicy.of(featuresOf(metamodels));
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
     * The published form of {@link #featuresOf}: comma-separated, which is exactly the syntax
     * {@code vellum.soft-conflicts.containment-features} uses — so a published policy and an operator-declared
     * one are interchangeable, and the configured set can remain a fallback rather than a second format.
     */
    public static String published(EPackage... metamodels) {
        return String.join(",", featuresOf(metamodels));
    }
}
