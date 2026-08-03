package com.humanfactor.emf.repository.tessera;

import org.eclipse.emf.ecore.EReference;

/**
 * The Tessera fragmentation seam (spec §14.4): decides which <b>containment</b> references
 * are <i>fragmenting</i> edges — an object placed through a fragmenting feature becomes the
 * root of a new partition. Only containment references may fragment; cross-references never
 * define partition boundaries.
 *
 * <p>This mirrors Tessera's {@code PartitioningStrategy.isFragmenting(EReference)} decision
 * as a one-method SPI, so the repository's partitioning stays defined over EMF metamodel
 * features without pulling in the Tessera runtime. The production binding delegates to a
 * Tessera {@code com.humanfactor.emf.partitioning.strategy.PartitioningStrategy} (built from
 * Ecore {@code EAnnotation}s and/or its programmatic designation API); the repository core
 * stays framework-independent behind this seam.
 */
@FunctionalInterface
public interface FragmentationPolicy {

    /**
     * Whether {@code containmentFeature} fragments the containment tree.
     *
     * @param containmentFeature a containment {@link EReference}
     * @return {@code true} if its targets start a new partition
     */
    boolean isFragmenting(EReference containmentFeature);
}
