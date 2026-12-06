package com.humanfactor.emf.repository.model.settings;

import com.humanfactor.emf.repository.conflict.FeatureConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A project's conflict settings as read from its graph: the blanket policy and the per-feature rules under
 * {@link Settings#SETTINGS_ROOT} (design note {@code docs/design/reserved-settings-model.md}).
 *
 * <p>A plain value. {@link #read} takes it from a project state; {@link #atIncomingHead} computes the settings a
 * merge must use — those committed at the head being merged in, never the local pending edits. The two views a
 * merge needs are derived from it: {@link #overlay} for detection (order and key rules) and {@link #joinKinds} for
 * resolution.
 *
 * <p><b>Reading is tolerant; committing is not.</b> A rule whose aspects contradict each other, or carry a value
 * outside the enumerations, is refused at commit by {@link SettingsInvariants}. A reader can still meet one — a
 * state committed before a check existed, or a branch — and must not throw over it, so it applies what it can:
 * an unknown literal is ignored, and of two rules for one feature the first in {@code rules} order is used.
 *
 * @param schemaVersion  the settings schema the root was written with, or {@code null}
 * @param conflictPolicy the committed blanket policy, a {@link Settings#CONFLICT_POLICIES} literal, or {@code null}
 *                       when unset — the client's own default then applies, as for a project with no settings
 * @param rules          the per-feature rules, in {@code rules} order
 */
public record ProjectSettings(String schemaVersion, String conflictPolicy, List<FeatureRule> rules) {

    /**
     * One per-feature rule.
     *
     * @param id      the rule element's id, in the {@code settings:rule:} namespace
     * @param feature the feature <em>name</em> an operation carries
     * @param order   an {@link Settings#ORDER_RULES} literal, or {@code null}
     * @param key     the attribute that must be unique among the feature's elements, or {@code null}
     * @param join    a {@link Settings#JOIN_KINDS} literal, or {@code null}
     */
    public record FeatureRule(ModelElementId id, String feature, String order, String key, String join) {
    }

    public ProjectSettings {
        rules = List.copyOf(rules);
    }

    /** The settings in {@code project}, or empty when it has no settings root — which means "behave as today". */
    public static Optional<ProjectSettings> read(Project project) {
        ModelElement root = project.elementForReading(Settings.SETTINGS_ROOT);
        if (root == null) {
            return Optional.empty();
        }
        List<FeatureRule> rules = new ArrayList<>();
        // allReferences(), not references(RULES): the per-feature accessor is get-or-create, so asking would write
        // an empty `rules` entry onto the root of the project being read (the shape EmfModelMapper.domainOnly notes).
        for (ModelElementId ruleId : root.allReferences().getOrDefault(Settings.RULES, List.of())) {
            ModelElement rule = project.elementForReading(ruleId);
            if (rule == null || !Settings.FEATURE_RULE.equals(rule.type())) {
                continue; // dangling or mistyped: refused at commit, skipped when read
            }
            rules.add(new FeatureRule(ruleId, string(rule, Settings.FEATURE), string(rule, Settings.ORDER),
                    string(rule, Settings.KEY), string(rule, Settings.JOIN)));
        }
        return Optional.of(new ProjectSettings(string(root, Settings.SCHEMA_VERSION),
                string(root, Settings.CONFLICT_POLICY), rules));
    }

    /**
     * The settings a merge must use: those committed at the incoming head, never the local pending edits (the
     * note's second merge rule), computed without materialising the head.
     *
     * <p>{@code workspace} is the replica as a merge finds it — base plus {@code local} applied — and
     * {@code incoming} the server's exact base→head span. When neither side touches the settings subtree the head's
     * settings are the workspace's, and this is a plain {@link #read}: the common case costs what reading costs. Only
     * when one does is the subtree copied out on its own, the local settings edits reversed, and the incoming ones
     * applied — a handful of elements, whatever the project's size. That is sound because an operation that touches
     * the subtree acts on settings elements only for the part of it that does, and a composite is split into its
     * primitive parts so a settings edit bundled with a domain edit is replayed without it.
     */
    public static Optional<ProjectSettings> atIncomingHead(Project workspace, List<AbstractOperation> local,
                                                           List<AbstractOperation> incoming) {
        boolean localTouches = Settings.touchesAny(local);
        boolean incomingTouches = Settings.touchesAny(incoming);
        if (!localTouches && !incomingTouches) {
            return read(workspace);
        }
        InMemoryProject subtree = new InMemoryProject();
        for (ModelElementId id : workspace.elementIds()) {
            if (Settings.isSettingsId(id)) {
                subtree.addElement(workspace.elementForReading(id).deepCopy());
            }
        }
        if (localTouches) {
            List<AbstractOperation> settingsLocal = settingsPrimitives(local);
            for (int i = settingsLocal.size() - 1; i >= 0; i--) {
                settingsLocal.get(i).reverse().apply(subtree);
            }
        }
        for (AbstractOperation op : settingsPrimitives(incoming)) {
            op.apply(subtree);
        }
        return read(subtree);
    }

    /** The blanket policy, when one is committed. */
    public Optional<String> policy() {
        return Optional.ofNullable(conflictPolicy).filter(Settings.CONFLICT_POLICIES::contains);
    }

    /** The rule for {@code feature}: the first in {@code rules} order, when there is one. */
    public Optional<FeatureRule> ruleFor(String feature) {
        for (FeatureRule rule : rules) {
            if (rule.feature() != null && rule.feature().equals(feature)) {
                return Optional.of(rule);
            }
        }
        return Optional.empty();
    }

    /** Whether any rule declares an order or a key — what detection needs to know. */
    public boolean declaresDetectionRules() {
        for (FeatureRule rule : effectiveRules().values()) {
            if (rule.order() != null || rule.key() != null) {
                return true;
            }
        }
        return false;
    }

    /** Whether any rule declares a key — what the server's keyed-uniqueness check needs to know. */
    public boolean declaresKeys() {
        for (FeatureRule rule : effectiveRules().values()) {
            if (isKey(rule.key())) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code base} with this project's order and key rules laid over it, feature by feature: a feature with a rule
     * takes the rule's answer for each aspect the rule sets, and every other answer is {@code base}'s. An explicit
     * project rule beats a derivation, as the {@code EAnnotation} already beats {@code isOrdered()}.
     */
    public FeatureConflictPolicy overlay(FeatureConflictPolicy base) {
        Map<String, FeatureRule> byFeature = effectiveRules();
        return new FeatureConflictPolicy() {
            @Override
            public boolean isOrdered(String feature) {
                FeatureRule rule = byFeature.get(feature);
                if (rule != null && "IGNORE".equals(rule.order())) {
                    return false;
                }
                if (rule != null && "SIGNIFICANT".equals(rule.order())) {
                    return true;
                }
                return base.isOrdered(feature);
            }

            @Override
            public Optional<String> uniqueKey(String feature) {
                FeatureRule rule = byFeature.get(feature);
                if (rule != null && isKey(rule.key())) {
                    return Optional.of(rule.key());
                }
                return base.uniqueKey(feature);
            }
        };
    }

    /** Feature → {@link Settings#JOIN_KINDS} literal, for every rule that declares a known join. */
    public Map<String, String> joinKinds() {
        Map<String, String> joins = new LinkedHashMap<>();
        effectiveRules().forEach((feature, rule) -> {
            if (rule.join() != null && Settings.JOIN_KINDS.contains(rule.join())) {
                joins.put(feature, rule.join());
            }
        });
        return joins;
    }

    /** One rule per feature, the first in {@code rules} order, skipping rules with no feature name. */
    private Map<String, FeatureRule> effectiveRules() {
        Map<String, FeatureRule> byFeature = new LinkedHashMap<>();
        for (FeatureRule rule : rules) {
            if (rule.feature() != null && !rule.feature().isEmpty()) {
                byFeature.putIfAbsent(rule.feature(), rule);
            }
        }
        return byFeature;
    }

    private static boolean isKey(String key) {
        return key != null && SettingsInvariants.isFeatureName(key);
    }

    private static String string(ModelElement element, String feature) {
        Object value = element.getAttribute(feature);
        return value == null ? null : value.toString();
    }

    /** Every primitive operation in {@code ops} that touches the settings subtree, in order. */
    private static List<AbstractOperation> settingsPrimitives(List<AbstractOperation> ops) {
        List<AbstractOperation> out = new ArrayList<>();
        for (AbstractOperation op : ops) {
            collect(op, out);
        }
        return out;
    }

    private static void collect(AbstractOperation op, List<AbstractOperation> out) {
        if (!op.subOperations().isEmpty()) {
            for (AbstractOperation sub : op.subOperations()) {
                collect(sub, out);
            }
        } else if (Settings.touches(op)) {
            out.add(op);
        }
    }
}
