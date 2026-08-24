package com.humanfactor.emf.repository.conflict;

import java.util.List;

/** The conflicts found between an incoming and a local set of operations (spec §8). */
public final class ConflictResult {

    private final List<Conflict> conflicts;

    public ConflictResult(List<Conflict> conflicts) {
        this.conflicts = List.copyOf(conflicts);
    }

    public List<Conflict> conflicts() {
        return conflicts;
    }

    public boolean hasConflict() {
        return !conflicts.isEmpty();
    }

    /** Whether any conflict requires interactive merging (spec §8.5). */
    public boolean hasHardConflict() {
        return conflicts.stream().anyMatch(c -> c.severity() == Severity.HARD);
    }

    /** Soft conflicts only — auto-mergeable, shown as warnings (spec §8.5). */
    public List<Conflict> softConflicts() {
        return java.util.Collections.unmodifiableList(
                conflicts.stream().filter(c -> c.severity() == Severity.SOFT)
                        .collect(java.util.stream.Collectors.toList()));
    }

    public Severity maxSeverity() {
        return conflicts.stream().map(Conflict::severity).reduce(Severity.NONE, Severity::max);
    }
}
