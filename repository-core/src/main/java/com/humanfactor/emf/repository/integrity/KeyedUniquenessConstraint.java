package com.humanfactor.emf.repository.integrity;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Built-in constraint (spec §8.5): within a feature the {@link FeatureConflictPolicy} declares keyed, no two
 * <em>distinct</em> elements may share a key value.
 *
 * <p>This is the server-side safety net for the client-side keyed-uniqueness rule (the
 * {@code FineGrainedConflictStrategy} overlay). That rule only catches two <b>concurrent</b> adds during a
 * merge — it compares an operation pair — so a duplicate introduced across <b>separate</b> commits has no pair
 * to compare and slips through: one client adds a book with an ISBN today, another adds a different book with the
 * same ISBN tomorrow. This constraint checks the <b>materialized state</b> and catches exactly that. The
 * <b>same</b> {@link FeatureConflictPolicy} declaration (hand-built or metamodel-derived) drives both venues.
 *
 * <p>Detection is global per feature — all elements referenced by that feature anywhere in the project — over
 * distinct elements only, so the same element referenced twice is never a duplicate. Elements with no key value
 * set are skipped: an unset key is a "missing key" concern, not a duplicate-key one.
 */
public final class KeyedUniquenessConstraint implements IntegrityConstraint {

    private final FeatureConflictPolicy policy;

    public KeyedUniquenessConstraint(FeatureConflictPolicy policy) {
        this.policy = policy;
    }

    /**
     * The constraint for a node with no metamodel: the keys come from each project's own reserved settings model,
     * read from the very state being checked (design note {@code docs/design/reserved-settings-model.md}).
     *
     * <p>This is what lets an EMF-free server run this check at all. A {@link FeatureConflictPolicy} used to come
     * only from {@code EmfModelMapper.conflictPolicy(ePackage)} or from code, and a server has neither, so the
     * constraint was built and never installed. Read per check rather than once, because the keys are part of the
     * project and change with it: a sweep of a branch head uses that head's rules. A project with no settings, or
     * with settings that declare no key, gets an empty result without the walk, so it pays for no check that checks
     * nothing.
     */
    public static IntegrityConstraint declaredBySettings() {
        return new IntegrityConstraint() {
            @Override
            public String name() {
                return "keyed-uniqueness";
            }

            @Override
            public List<IntegrityViolation> check(Project project) {
                return ProjectSettings.read(project)
                        .filter(ProjectSettings::declaresKeys)
                        .map(settings -> new KeyedUniquenessConstraint(
                                settings.overlay(FeatureConflictPolicy.defaults())).check(project))
                        .orElse(List.of());
            }
        };
    }

    @Override
    public String name() {
        return "keyed-uniqueness";
    }

    @Override
    public List<IntegrityViolation> check(Project project) {
        Map<String, String> keyAttributeByFeature = new LinkedHashMap<>();
        // feature -> (key value -> the distinct elements carrying it under that feature)
        Map<String, Map<Object, List<ModelElementId>>> holdersByFeatureKey = new LinkedHashMap<>();

        for (ModelElementId parentId : project.elementIds()) {
            ModelElement parent = project.element(parentId);
            for (Map.Entry<String, List<ModelElementId>> ref : parent.allReferences().entrySet()) {
                String feature = ref.getKey();
                Optional<String> keyAttribute = policy.uniqueKey(feature);
                if (keyAttribute.isEmpty()) {
                    continue;
                }
                keyAttributeByFeature.put(feature, keyAttribute.get());
                Map<Object, List<ModelElementId>> byKey =
                        holdersByFeatureKey.computeIfAbsent(feature, f -> new LinkedHashMap<>());
                for (ModelElementId childId : ref.getValue()) {
                    ModelElement child = project.element(childId);
                    if (child == null) {
                        continue; // dangling target — the referential constraint's concern, not ours
                    }
                    Object keyValue = child.getAttribute(keyAttribute.get());
                    if (keyValue == null) {
                        continue; // key not set — not a duplicate-key subject
                    }
                    List<ModelElementId> holders = byKey.computeIfAbsent(keyValue, k -> new ArrayList<>());
                    if (!holders.contains(childId)) {
                        holders.add(childId); // distinct elements only
                    }
                }
            }
        }

        List<IntegrityViolation> violations = new ArrayList<>();
        holdersByFeatureKey.forEach((feature, byKey) ->
                byKey.forEach((keyValue, holders) -> {
                    if (holders.size() > 1) {
                        violations.add(new IntegrityViolation(name(),
                                "duplicate key in '" + feature + "' ["
                                        + keyAttributeByFeature.get(feature) + "=" + keyValue + "]: " + holders,
                                holders));
                    }
                }));
        return violations;
    }
}
