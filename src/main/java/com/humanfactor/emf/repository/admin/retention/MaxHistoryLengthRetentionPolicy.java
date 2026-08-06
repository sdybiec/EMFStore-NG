package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the newest {@code keep} versions of a branch; older interior versions become
 * pruning candidates (the root is always retained as the re-baseline anchor).
 */
public final class MaxHistoryLengthRetentionPolicy implements RetentionPolicy {

    private final int keep;

    public MaxHistoryLengthRetentionPolicy(int keep) {
        this.keep = Math.max(1, keep);
    }

    @Override
    public List<VersionId> selectForPruning(List<Version> history) {
        List<VersionId> prune = new ArrayList<>();
        int cutoff = history.size() - keep; // prune indices [1, cutoff)
        for (int i = 1; i < cutoff; i++) {
            prune.add(history.get(i).id());
        }
        return prune;
    }
}
