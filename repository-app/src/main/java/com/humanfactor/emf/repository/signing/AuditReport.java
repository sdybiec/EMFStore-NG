package com.humanfactor.emf.repository.signing;

import java.util.List;

/**
 * The result of auditing a project's signed history (spec §14.5): a {@link CommitAudit} per commit, in order,
 * plus the whole-history verdict. A history is {@link #fullyTrusted()} only if every commit is trusted and
 * correctly chained; {@link #firstProblemIndex()} pinpoints where an audit first fails.
 */
public record AuditReport(List<CommitAudit> commits) {

    public AuditReport {
        commits = List.copyOf(commits);
    }

    /** Whether every commit in the history is trusted and correctly chained. */
    public boolean fullyTrusted() {
        return commits.stream().allMatch(CommitAudit::ok);
    }

    /** The index of the first commit that fails the audit, or {@code -1} if the whole history is trusted. */
    public int firstProblemIndex() {
        for (int i = 0; i < commits.size(); i++) {
            if (!commits.get(i).ok()) {
                return i;
            }
        }
        return -1;
    }
}
