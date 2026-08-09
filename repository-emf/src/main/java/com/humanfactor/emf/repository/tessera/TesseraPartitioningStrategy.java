package com.humanfactor.emf.repository.tessera;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.partition.ContainmentFragmentingStrategy;
import com.humanfactor.emf.repository.partition.Partition;
import com.humanfactor.emf.repository.partition.PartitioningStrategy;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The <b>Tessera</b> partitioning adapter (spec §14.4): binds Tessera's EMF-metamodel
 * fragmentation decision to the repository's metamodel-agnostic {@link PartitioningStrategy}.
 *
 * <p>The repository core partitions a {@link Project} over string-named features; Tessera
 * decides fragmentation over Ecore {@link EReference}s. This adapter closes the gap: it
 * scans the metamodel's <em>containment</em> references, asks the {@link FragmentationPolicy}
 * (the Tessera seam) which of them fragment, and delegates to the core
 * {@link ContainmentFragmentingStrategy} with the resulting feature-name sets — fragmenting
 * feature names split at their targets, the remaining containment names hold a partition
 * together. The versioning engine sees only the SPI it already knows; only this adapter
 * touches EMF metamodel types.
 */
public final class TesseraPartitioningStrategy implements PartitioningStrategy {

    private final FragmentationPolicy policy;
    private final List<EPackage> metamodels;

    public TesseraPartitioningStrategy(FragmentationPolicy policy, EPackage... metamodels) {
        this.policy = policy;
        this.metamodels = List.of(metamodels);
    }

    @Override
    public List<Partition> partition(Project project) {
        Set<String> containment = new LinkedHashSet<>();
        Set<String> fragmenting = new LinkedHashSet<>();
        for (EPackage metamodel : metamodels) {
            for (EClassifier classifier : metamodel.getEClassifiers()) {
                if (!(classifier instanceof EClass eClass)) {
                    continue;
                }
                for (EReference reference : eClass.getEAllReferences()) {
                    if (!reference.isContainment()) {
                        continue; // only containment references may fragment
                    }
                    if (policy.isFragmenting(reference)) {
                        fragmenting.add(reference.getName());
                    } else {
                        containment.add(reference.getName());
                    }
                }
            }
        }
        containment.removeAll(fragmenting); // a name that ever fragments wins
        return new ContainmentFragmentingStrategy(containment, fragmenting).partition(project);
    }
}
