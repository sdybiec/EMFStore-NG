package com.humanfactor.emf.repository.mining;

import com.humanfactor.emf.repository.conflict.ConflictDetectionStrategy;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.history.ChangeSummary;
import com.humanfactor.emf.repository.history.OperationStats;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Version;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Batch repository-mining over stored history (spec §11): aggregate metrics plus a
 * strategy-driven conflict measurement — the methodology used to compare
 * conflict-detection strategies in the operation-based-conflict-detection paper.
 */
public final class RepositoryMiner {

    private final VersioningEngine engine;

    public RepositoryMiner(VersioningEngine engine) {
        this.engine = engine;
    }

    /** Aggregate statistics for a branch's history. */
    public MiningReport mine(String projectId, String branch) {
        List<Version> versions = engine.history(projectId, branch);
        Map<String, Integer> byAuthor = new LinkedHashMap<>();
        List<AbstractOperation> all = new ArrayList<>();
        int maxSize = 0;
        int commitCount = 0;

        for (Version v : versions) {
            String author = v.changePackage().logMessage().author();
            byAuthor.merge(author, 1, Integer::sum);
            int size = v.changePackage().operations().size();
            if (v.previous() != null) { // exclude the empty root change package from size stats
                maxSize = Math.max(maxSize, size);
                commitCount++;
            }
            all.addAll(v.changePackage().operations());
        }

        ChangeSummary totals = OperationStats.summarize(all);
        double avgSize = commitCount == 0 ? 0.0 : (double) totals.primitives() / commitCount;
        return new MiningReport(versions.size(), byAuthor, totals, avgSize, maxSize);
    }

    /**
     * Counts adjacent commits that a strategy flags as conflicting — treating each
     * commit as incoming against its predecessor as local. A demonstrator of the paper's
     * replay-a-strategy-over-history methodology (not true concurrency, which requires
     * recorded update events, spec §11).
     */
    public int conflictingAdjacentCommits(String projectId, String branch,
                                          ConflictDetectionStrategy strategy) {
        ConflictDetector detector = new ConflictDetector(strategy);
        List<Version> versions = engine.history(projectId, branch);
        int conflicting = 0;
        for (int i = 2; i < versions.size(); i++) {
            List<AbstractOperation> local = versions.get(i - 1).changePackage().operations();
            List<AbstractOperation> incoming = versions.get(i).changePackage().operations();
            if (detector.detect(incoming, local).hasHardConflict()) {
                conflicting++;
            }
        }
        return conflicting;
    }
}
