package com.humanfactor.emf.repository.model.settings;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The settings model's edits as ordinary operations — the note's "How it rides the algebra" table, built against a
 * project state so old values and indices are exact (design note {@code docs/design/reserved-settings-model.md}).
 *
 * <p>Nothing here applies or records anything: each method returns the one operation that makes the change, and the
 * caller applies and records it the way it records any edit. Every operation touches only the settings subtree, so
 * {@link Settings#touches} is true for each, and a commit carrying one needs {@code ADMIN}.
 *
 * <p>The settings root is created lazily, by the first edit, inside that edit's composite: absence is the default
 * and a project with no settings behaves exactly as before, so nothing creates the root just to read it.
 */
public final class SettingsEdits {

    private SettingsEdits() {
    }

    /** Sets (or, with {@code null}, unsets) the blanket conflict policy. */
    public static AbstractOperation setConflictPolicy(Project project, String policy) {
        if (policy != null) {
            requireLiteral(policy, Settings.CONFLICT_POLICIES, Settings.CONFLICT_POLICY);
        }
        List<AbstractOperation> ops = new ArrayList<>();
        ModelElement root = rootOrCreate(project, ops);
        Object old = root == null ? null : root.getAttribute(Settings.CONFLICT_POLICY);
        ops.add(new AttributeOperation(Settings.SETTINGS_ROOT, Settings.CONFLICT_POLICY, old, policy));
        return composite(ops, "set the project's conflict policy");
    }

    /**
     * Adds a rule for {@code feature}. Any of {@code order}, {@code key} and {@code join} may be {@code null}; the
     * invariants on combining them are the server's to enforce at commit, so a client offline can still record the
     * edit and learn at push that it was refused.
     */
    public static AbstractOperation addRule(Project project, String feature, String order, String key, String join) {
        Objects.requireNonNull(feature, "feature");
        if (order != null) {
            requireLiteral(order, Settings.ORDER_RULES, Settings.ORDER);
        }
        if (join != null) {
            requireLiteral(join, Settings.JOIN_KINDS, Settings.JOIN);
        }
        List<AbstractOperation> ops = new ArrayList<>();
        ModelElement root = rootOrCreate(project, ops);
        InMemoryModelElement rule = new InMemoryModelElement(Settings.newRuleId(), Settings.FEATURE_RULE);
        rule.setAttribute(Settings.FEATURE, feature);
        rule.setAttribute(Settings.ORDER, order);
        rule.setAttribute(Settings.KEY, key);
        rule.setAttribute(Settings.JOIN, join);
        ops.add(new CreateDeleteOperation(rule, false));
        int end = root == null ? 0 : rules(root).size();
        ops.add(new MultiReferenceOperation(Settings.SETTINGS_ROOT, Settings.RULES, true, end, List.of(rule.id())));
        return composite(ops, "add the conflict rule for " + feature);
    }

    /** Sets (or, with {@code null}, unsets) one aspect — {@code order}, {@code key} or {@code join} — of a rule. */
    public static AbstractOperation setRuleAspect(Project project, ModelElementId ruleId, String aspect, String value) {
        if (!Settings.RULE_ASPECTS.contains(aspect)) {
            throw new IllegalArgumentException("a rule's aspects are " + Settings.RULE_ASPECTS + ", not " + aspect);
        }
        if (value != null && Settings.ORDER.equals(aspect)) {
            requireLiteral(value, Settings.ORDER_RULES, aspect);
        }
        if (value != null && Settings.JOIN.equals(aspect)) {
            requireLiteral(value, Settings.JOIN_KINDS, aspect);
        }
        ModelElement rule = requireRule(project, ruleId);
        return new AttributeOperation(ruleId, aspect, rule.getAttribute(aspect), value);
    }

    /** Removes a rule: unlinks it from {@code rules} and deletes it, as one composite. */
    public static AbstractOperation removeRule(Project project, ModelElementId ruleId) {
        ModelElement rule = requireRule(project, ruleId);
        ModelElement root = project.elementForReading(Settings.SETTINGS_ROOT);
        int index = root == null ? -1 : rules(root).indexOf(ruleId);
        List<AbstractOperation> ops = new ArrayList<>();
        if (index >= 0) {
            ops.add(new MultiReferenceOperation(Settings.SETTINGS_ROOT, Settings.RULES, false, index,
                    List.of(ruleId)));
        }
        ops.add(new CreateDeleteOperation(rule.deepCopy(), true));
        return composite(ops, "remove the conflict rule for " + rule.getAttribute(Settings.FEATURE));
    }

    /** The root, or {@code null} after adding its creation to {@code ops}. */
    private static ModelElement rootOrCreate(Project project, List<AbstractOperation> ops) {
        ModelElement root = project.elementForReading(Settings.SETTINGS_ROOT);
        if (root == null) {
            InMemoryModelElement created = new InMemoryModelElement(Settings.SETTINGS_ROOT, Settings.PROJECT_SETTINGS);
            created.setAttribute(Settings.SCHEMA_VERSION, Settings.CURRENT_SCHEMA_VERSION);
            ops.add(new CreateDeleteOperation(created, false));
        }
        return root;
    }

    private static ModelElement requireRule(Project project, ModelElementId ruleId) {
        ModelElement rule = project.elementForReading(ruleId);
        if (rule == null || !Settings.FEATURE_RULE.equals(rule.type())) {
            throw new IllegalArgumentException("no FeatureRule " + ruleId + " in this project");
        }
        return rule;
    }

    private static List<ModelElementId> rules(ModelElement root) {
        return root.allReferences().getOrDefault(Settings.RULES, List.of());
    }

    private static AbstractOperation composite(List<AbstractOperation> ops, String label) {
        return ops.size() == 1 ? ops.get(0) : new CompositeOperation(ops, Settings.SETTINGS_ROOT, label);
    }

    private static void requireLiteral(String value, List<String> literals, String feature) {
        if (!literals.contains(value)) {
            throw new IllegalArgumentException(feature + " must be one of " + literals + ", not " + value);
        }
    }
}
