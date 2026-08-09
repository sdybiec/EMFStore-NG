package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;

/**
 * Server-side model-integrity (soft-conflict) computation (spec §8.5). Because these
 * checks are global and expensive and need no direct user interaction, they run on the
 * server — synchronously here; a scheduler invokes {@link #checkBranch} at configurable
 * intervals (build-server style) in production.
 */
public final class SoftConflictService {

    private final VersioningEngine engine;
    private final IntegrityChecker checker;

    public SoftConflictService(VersioningEngine engine, IntegrityChecker checker) {
        this.engine = engine;
        this.checker = checker;
    }

    /** Integrity violations at a specific version. */
    public List<IntegrityViolation> checkVersion(String projectId, VersionId versionId) {
        Project state = engine.resolve(projectId, versionId);
        return checker.check(state);
    }

    /** Integrity violations across every version on a branch (the async batch job). */
    public Map<VersionId, List<IntegrityViolation>> checkBranch(String projectId, String branch) {
        Map<VersionId, List<IntegrityViolation>> byVersion = new LinkedHashMap<>();
        for (Version v : engine.history(projectId, branch)) {
            List<IntegrityViolation> violations = checkVersion(projectId, v.id());
            if (!violations.isEmpty()) {
                byVersion.put(v.id(), violations);
            }
        }
        return byVersion;
    }

    public List<IntegrityViolation> checkBranchHead(String projectId, String branch) {
        Branch b = engine.requireBranch(projectId, branch);
        return checkVersion(projectId, b.head());
    }
}
