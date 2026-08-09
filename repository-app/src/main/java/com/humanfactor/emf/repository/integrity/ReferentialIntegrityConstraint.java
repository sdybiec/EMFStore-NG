package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Built-in constraint: every reference target must exist in the project — no dangling
 * links (spec §8.5). A useful default because operation-based merging should never leave
 * a dangling reference, so a violation flags a real integrity problem.
 */
public final class ReferentialIntegrityConstraint implements IntegrityConstraint {

    @Override
    public String name() {
        return "referential-integrity";
    }

    @Override
    public List<IntegrityViolation> check(Project project) {
        List<IntegrityViolation> violations = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            for (Map.Entry<String, List<ModelElementId>> ref : element.allReferences().entrySet()) {
                for (ModelElementId target : ref.getValue()) {
                    if (!project.contains(target)) {
                        violations.add(new IntegrityViolation(name(),
                                "dangling reference: " + id + "." + ref.getKey() + " -> " + target,
                                List.of(id, target)));
                    }
                }
            }
        }
        return violations;
    }
}
