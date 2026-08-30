package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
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
 *
 * <p><b>An element can be referenced through four structures, not one.</b> This class checked only
 * {@link ModelElement#allReferences()} while its own contract said "every reference target", so a target held by a
 * feature map or a keyed map was invisible to it: deleting that target left a dangling edge the constraint declared
 * clean. Measured, three of the four paths dangled silently. The other three are:
 *
 * <ul>
 *   <li>{@link ModelElement#allFeatureMaps()} — a {@code FeatureMapEntry} whose value is a reference;</li>
 *   <li>{@link ModelElement#allMaps()} <i>values</i> — a {@code MapValue} that is a reference;</li>
 *   <li>{@link ModelElement#allMaps()} <i>keys</i> — a map keyed by {@code ModelElementId} (EMF {@code EObject}
 *       keys), where the key itself is the edge.</li>
 * </ul>
 *
 * <p>The map-key case is the one most easily missed, because a key does not look like a reference until you
 * remember that this model permits element-valued keys at all.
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
                    report(project, violations, id, ref.getKey(), target, "reference");
                }
            }
            for (Map.Entry<String, List<FeatureMapEntry>> fm : element.allFeatureMaps().entrySet()) {
                for (FeatureMapEntry entry : fm.getValue()) {
                    if (entry.isReference()) {
                        report(project, violations, id, fm.getKey(), entry.value().reference(), "feature-map entry");
                    }
                }
            }
            for (Map.Entry<String, Map<Object, MapValue>> mf : element.allMaps().entrySet()) {
                for (Map.Entry<Object, MapValue> e : mf.getValue().entrySet()) {
                    if (e.getKey() instanceof ModelElementId keyTarget) {
                        report(project, violations, id, mf.getKey(), keyTarget, "map key");
                    }
                    if (e.getValue() != null && e.getValue().isReference()) {
                        report(project, violations, id, mf.getKey(), e.getValue().reference(), "map value");
                    }
                }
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
