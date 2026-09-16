package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.integrity.IntegrityChecker;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /**
     * Violations at <b>every branch head</b> of one project, keyed by branch name — branches with none are
     * omitted, so an empty map means the project is sound.
     *
     * <h2>Why heads and not {@link #checkBranch}</h2>
     * This is the unit the scheduled sweep and the operator's on-demand check both run, and it is the one that
     * answers the question either of them is actually asking: <em>is what people are working on right now
     * sound?</em> {@link #checkBranch} materializes and checks every version in a branch's history, which for a
     * project with a thousand commits is a thousand full state materializations to re-answer a question about
     * nine hundred and ninety-nine states nobody can edit any more. History is immutable — a violation at an
     * interior version was either reported when that version was the head or was introduced by a defect in the
     * store, which is {@code IntegrityVerifier}'s subject rather than this one.
     *
     * <p>The cost is that a violation which existed at an interior version and was later repaired is not
     * reported here. That is the intended reading: a soft conflict is advisory and actionable, and there is no
     * action available on a state that has already been superseded.
     */
    public Map<String, List<IntegrityViolation>> checkProjectHeads(String projectId) {
        Map<String, List<IntegrityViolation>> byBranch = new LinkedHashMap<>();
        for (Branch branch : engine.branches(projectId)) {
            List<IntegrityViolation> violations = checkVersion(projectId, branch.head());
            if (!violations.isEmpty()) {
                byBranch.put(branch.name(), violations);
            }
        }
        return byBranch;
    }
}
