package com.humanfactor.emf.repository.model.settings;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The settings model's invariants, as a check over a project state (design note
 * {@code docs/design/reserved-settings-model.md}, "Identity &amp; invariants").
 *
 * <p>Run by the server at commit, on the state a commit would produce, and only for a commit that touches the
 * settings subtree. A warning would not do: a contradictory rule changes how merges resolve before anyone reads
 * it, so a commit that breaks any of these is refused whole.
 *
 * <ol>
 *   <li>A rule's {@code feature} is non-empty and unique among the rules.</li>
 *   <li>A rule sets either {@code join} or {@code order}/{@code key}, never both: a join resolves a value conflict
 *       on a single-valued feature, order and key govern a many-valued reference.</li>
 *   <li>{@code key} is a syntactically valid feature name. Whether it names a real attribute needs a metamodel,
 *       which the server does not have.</li>
 *   <li>At most one {@code ProjectSettings}, and only at {@code settings:root}.</li>
 * </ol>
 *
 * <p>Two more keep the reader's tolerance from being load-bearing: every enumeration-typed value is one of its
 * literals, and every element of a settings type lives in the {@code settings:} namespace — the namespace is what
 * the server's {@code ADMIN} check reads, so a rule outside it would be one a {@code WRITE} holder could edit.
 */
public final class SettingsInvariants {

    private SettingsInvariants() {
    }

    /** Every broken invariant in {@code project}, each as one readable sentence; empty when the settings are sound. */
    public static List<String> check(Project project) {
        List<String> violations = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.elementForReading(id);
            if (element == null) {
                continue;
            }
            String type = element.type();
            if (Settings.PROJECT_SETTINGS.equals(type) && !Settings.SETTINGS_ROOT.equals(id)) {
                violations.add("a second ProjectSettings element, " + id.value()
                        + ": the only one allowed is " + Settings.SETTINGS_ROOT.value());
            } else if (Settings.FEATURE_RULE.equals(type) && !id.value().startsWith(Settings.RULE_ID_PREFIX)) {
                violations.add("FeatureRule " + id.value() + " is outside the " + Settings.RULE_ID_PREFIX
                        + " id namespace");
            }
        }
        ModelElement root = project.elementForReading(Settings.SETTINGS_ROOT);
        if (root == null) {
            return violations;
        }
        if (!Settings.PROJECT_SETTINGS.equals(root.type())) {
            violations.add(Settings.SETTINGS_ROOT.value() + " is a " + root.type() + ", not a ProjectSettings");
            return violations;
        }
        literal(violations, Settings.SETTINGS_ROOT, Settings.CONFLICT_POLICY,
                root.getAttribute(Settings.CONFLICT_POLICY), Settings.CONFLICT_POLICIES);

        Set<String> features = new HashSet<>();
        Set<ModelElementId> seen = new HashSet<>();
        for (ModelElementId ruleId : root.allReferences().getOrDefault(Settings.RULES, List.of())) {
            ModelElement rule = project.elementForReading(ruleId);
            if (rule == null) {
                violations.add("rules names " + ruleId.value() + ", which does not exist");
                continue;
            }
            if (!Settings.FEATURE_RULE.equals(rule.type())) {
                violations.add("rules holds " + ruleId.value() + ", a " + rule.type() + ", not a FeatureRule");
                continue;
            }
            if (!seen.add(ruleId)) {
                violations.add("rules holds " + ruleId.value() + " twice");
                continue;
            }
            Object feature = rule.getAttribute(Settings.FEATURE);
            if (feature == null || feature.toString().isEmpty()) {
                violations.add("rule " + ruleId.value() + " names no feature");
            } else if (!features.add(feature.toString())) {
                violations.add("two rules for feature '" + feature + "'");
            }
            Object order = rule.getAttribute(Settings.ORDER);
            Object key = rule.getAttribute(Settings.KEY);
            Object join = rule.getAttribute(Settings.JOIN);
            if (join != null && (order != null || key != null)) {
                violations.add("rule for '" + feature + "' sets a join and an order or key: a join resolves a "
                        + "value conflict on a single-valued feature, order and key govern a many-valued one");
            }
            if (key != null && !isFeatureName(key.toString())) {
                violations.add("rule for '" + feature + "' has key '" + key + "', which is not a feature name");
            }
            literal(violations, ruleId, Settings.ORDER, order, Settings.ORDER_RULES);
            literal(violations, ruleId, Settings.JOIN, join, Settings.JOIN_KINDS);
        }
        return violations;
    }

    /**
     * Whether {@code name} is syntactically a feature name: a letter or underscore, then letters, digits or
     * underscores. Written out rather than as a regex because this class is transpiled to the browser engine,
     * whose emulated JRE has no {@code java.util.regex}.
     */
    public static boolean isFeatureName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean letter = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
            boolean digit = c >= '0' && c <= '9';
            if (!(letter || (i > 0 && digit))) {
                return false;
            }
        }
        return true;
    }

    private static void literal(List<String> violations, ModelElementId owner, String feature, Object value,
                                List<String> literals) {
        if (value != null && !literals.contains(value.toString())) {
            violations.add(owner.value() + "." + feature + " is '" + value + "', not one of " + literals);
        }
    }
}
