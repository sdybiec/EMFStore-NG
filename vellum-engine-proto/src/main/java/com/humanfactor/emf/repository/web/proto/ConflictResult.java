package com.humanfactor.emf.repository.web.proto;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The conflicts found between an incoming and a local set of operations — the real {@code conflict.ConflictResult},
 * down-levelled. The class body was already Java-8-shaped; the only changes are the Java 16 {@code Stream.toList()}
 * calls, rewritten to explicit loops so the slice avoids that JRE surface. (The real class also uses
 * {@code List.copyOf}, Java 10, replaced here with {@code unmodifiableList(new ArrayList<>(..))}.)
 */
public final class ConflictResult {

    private final List<Conflict> conflicts;

    public ConflictResult(List<Conflict> conflicts) {
        this.conflicts = Collections.unmodifiableList(new ArrayList<Conflict>(conflicts));
    }

    public List<Conflict> conflicts() {
        return conflicts;
    }

    public boolean hasConflict() {
        return !conflicts.isEmpty();
    }

    /** Whether any conflict requires interactive merging. */
    public boolean hasHardConflict() {
        for (Conflict c : conflicts) {
            if (c.severity() == Severity.HARD) {
                return true;
            }
        }
        return false;
    }

    /*
     * DOWN-LEVEL — Stream.toList() (Java 16) → explicit loop.
     * Original: `return conflicts.stream().filter(c -> c.severity() == Severity.SOFT).toList();`
     */
    public List<Conflict> softConflicts() {
        List<Conflict> soft = new ArrayList<Conflict>();
        for (Conflict c : conflicts) {
            if (c.severity() == Severity.SOFT) {
                soft.add(c);
            }
        }
        return Collections.unmodifiableList(soft);
    }

    public Severity maxSeverity() {
        Severity max = Severity.NONE;
        for (Conflict c : conflicts) {
            max = Severity.max(max, c.severity());
        }
        return max;
    }
}
