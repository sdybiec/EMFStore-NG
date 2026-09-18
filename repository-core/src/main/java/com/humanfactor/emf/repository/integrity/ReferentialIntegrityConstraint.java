package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.IntroducedEdges;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in constraint: every reference target must exist in the project — no dangling
 * links (spec §8.5). A violation is advisory (a soft conflict), which is the system's settled answer for a
 * condition of a <em>state</em> rather than a malformed request.
 *
 * <p><b>An element can be referenced through four structures, not one.</b> This class checked only
 * {@link ModelElement#allReferences()} while its own contract said "every reference target", so a target held by a
 * feature map or a keyed map was invisible to it: deleting that target left a dangling edge the constraint declared
 * clean. Measured, three of the four paths dangled silently, the map key being the one most easily missed —
 * a key does not look like a reference until you remember that this model permits element-valued keys at all.
 *
 * <p>The enumeration now lives in {@link IntroducedEdges}, shared with the trust boundary, which asks the same
 * question of a change that this asks of a state. They were written separately the first time and the boundary's
 * half went unwritten for long enough to become a design note; one walker is the answer to both, and
 * {@code EveryEdgeBearingFeatureIsKnownTest} fails when the model grows a fifth structure for either to miss.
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
            for (IntroducedEdges.Edge edge : IntroducedEdges.of(project.element(id))) {
                report(project, violations, id, edge.feature(), edge.target(), edge.via());
            }
        }
        return violations;
    }

    private void report(Project project, List<IntegrityViolation> violations,
                        ModelElementId owner, String feature, ModelElementId target, String via) {
        if (target != null && !project.contains(target)) {
            violations.add(new IntegrityViolation(name(),
                    "dangling " + via + ": " + owner + "." + feature + " -> " + target,
                    List.of(owner, target)));
        }
    }
}
