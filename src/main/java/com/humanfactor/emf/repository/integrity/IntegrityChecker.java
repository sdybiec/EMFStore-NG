package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;

/** Runs a set of {@link IntegrityConstraint}s over a project state (spec §8.5). */
public final class IntegrityChecker {

    private final List<IntegrityConstraint> constraints = new ArrayList<>();

    public IntegrityChecker(IntegrityConstraint... constraints) {
        this.constraints.addAll(List.of(constraints));
    }

    public IntegrityChecker add(IntegrityConstraint constraint) {
        constraints.add(constraint);
        return this;
    }

    /** All violations across all constraints (empty = model integrity holds). */
    public List<IntegrityViolation> check(Project project) {
        List<IntegrityViolation> all = new ArrayList<>();
        for (IntegrityConstraint constraint : constraints) {
            all.addAll(constraint.check(project));
        }
        return all;
    }
}
