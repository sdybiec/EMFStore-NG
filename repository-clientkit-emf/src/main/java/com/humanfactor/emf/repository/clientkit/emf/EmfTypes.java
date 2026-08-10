package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.ResourceSet;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Resolves an {@link EClass} by simple name across more than one metamodel (spec §6.1). The
 * {@link Project} graph keys each element only by its {@code EClass} <em>name</em>, so rebuilding EMF
 * from it needs to find that class — and a cross-metamodel type like the library's external
 * {@code Person} lives in a <em>different</em> {@link EPackage}, reachable only through the reference
 * that targets it ({@code Library.patrons}). This looks in the preferred package first, then every
 * package reachable from it by following reference target types, then the resource set's registry, so an
 * external type reconstructs by name without the caller having to pre-register it.
 */
final class EmfTypes {

    private EmfTypes() {
    }

    /** The {@link EClass} named {@code name}, preferring {@code preferred}, else a reachable/registered package. */
    static EClass resolve(ResourceSet resourceSet, EPackage preferred, String name) {
        EClass found = classIn(preferred, name);
        if (found != null) {
            return found;
        }
        for (EPackage pkg : reachable(preferred)) {
            found = classIn(pkg, name);
            if (found != null) {
                return found;
            }
        }
        if (resourceSet != null) {
            for (Object pkg : resourceSet.getPackageRegistry().values()) {
                if (pkg instanceof EPackage ePackage && (found = classIn(ePackage, name)) != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** Every package reachable from {@code root} by following reference target types, transitively. */
    static Set<EPackage> reachable(EPackage root) {
        Set<EPackage> seen = new LinkedHashSet<>();
        Deque<EPackage> queue = new ArrayDeque<>();
        if (root != null) {
            seen.add(root);
            queue.add(root);
        }
        while (!queue.isEmpty()) {
            for (EClassifier classifier : queue.poll().getEClassifiers()) {
                if (classifier instanceof EClass eClass) {
                    for (EReference reference : eClass.getEAllReferences()) {
                        EClass target = reference.getEReferenceType();
                        EPackage pkg = target == null ? null : target.getEPackage();
                        if (pkg != null && seen.add(pkg)) {
                            queue.add(pkg);
                        }
                    }
                }
            }
        }
        return seen;
    }

    private static EClass classIn(EPackage pkg, String name) {
        return pkg != null && pkg.getEClassifier(name) instanceof EClass eClass ? eClass : null;
    }
}
