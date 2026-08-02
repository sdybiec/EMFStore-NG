package com.humanfactor.emf.emfstore.partition;

import com.humanfactor.emf.emfstore.model.Project;

import java.util.List;

/**
 * Decides where partition boundaries fall for large-model handling (spec §14.4). The
 * production binding is the <b>Tessera</b> framework; the default here is
 * {@link NoPartitioningStrategy} (whole project = one partition), so small projects are
 * unaffected.
 */
public interface PartitioningStrategy {

    List<Partition> partition(Project project);
}
