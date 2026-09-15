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
        return ContainmentPolicy.of(containment);
    }
}
