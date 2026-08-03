package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Conflict-detection context (spec §8.3): applies a {@link ConflictDetectionStrategy} to
 * detect conflicts between a set of incoming and local operations, and to compute the
 * transitive closure of the {@code requires} relation used by merging (spec §8.4).
 *
 * <p>The strategy is swappable at runtime via {@link ConflictDetectionConfig}.
 */
public final class ConflictDetector {

    private final ConflictDetectionConfig config;

    public ConflictDetector(ConflictDetectionStrategy strategy) {
        this(new ConflictDetectionConfig(strategy));
    }

    public ConflictDetector(ConflictDetectionConfig config) {
        this.config = config;
    }

    public ConflictDetectionConfig config() {
        return config;
    }

    public Severity conflicts(AbstractOperation a, AbstractOperation b) {
        return config.strategy().conflicts(a, b);
    }

    public boolean requires(AbstractOperation a, AbstractOperation b) {
        return config.strategy().requires(a, b);
    }

    /** All conflicts between the incoming and local operation sets. */
    public ConflictResult detect(List<AbstractOperation> incoming, List<AbstractOperation> local) {
        List<Conflict> conflicts = new ArrayList<>();
        for (AbstractOperation l : local) {
            for (AbstractOperation i : incoming) {
                Severity s = conflicts(l, i);
                if (s.isConflict()) {
                    conflicts.add(new Conflict(l, i, s));
                }
            }
        }
        return new ConflictResult(conflicts);
    }

    /**
     * The transitive closure of operations from {@code universe} that {@code op}
     * requires — directly or through intermediate requirements (spec §8.4). Uses object
     * identity, so equal-but-distinct operations are treated separately.
     */
    public Set<AbstractOperation> requiresClosure(AbstractOperation op, List<AbstractOperation> universe) {
        Set<AbstractOperation> required = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<AbstractOperation> work = new ArrayDeque<>();
        work.add(op);
        while (!work.isEmpty()) {
            AbstractOperation current = work.poll();
            for (AbstractOperation candidate : universe) {
                if (candidate == current) {
                    continue;
                }
                if (requires(current, candidate) && required.add(candidate)) {
                    work.add(candidate);
                }
            }
        }
        return required;
    }
}
