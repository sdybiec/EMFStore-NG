package com.humanfactor.emf.repository.mining;

import com.humanfactor.emf.repository.history.ChangeSummary;

import java.util.Map;

/**
 * Aggregate statistics mined from a project's stored history (spec §11): version count,
 * commits per author, total change composition, and change-package sizes.
 */
public record MiningReport(int versionCount,
                           Map<String, Integer> commitsByAuthor,
                           ChangeSummary totals,
                           double averageChangePackageSize,
                           int maxChangePackageSize) {

    public MiningReport {
        commitsByAuthor = Map.copyOf(commitsByAuthor);
    }
}
