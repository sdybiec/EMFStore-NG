package com.humanfactor.emf.repository.model.settings;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The reserved settings model's vocabulary: EMF-free constants, in the style of the structure model's
 * {@code Structure} (design note {@code docs/design/reserved-settings-model.md}).
 *
 * <p>A project's conflict settings are ordinary elements in its own graph, under the well-known root
 * {@link #SETTINGS_ROOT}: one {@value #PROJECT_SETTINGS} element and the {@value #FEATURE_RULE} elements its
 * {@value #RULES} reference holds. So a change to them is an ordinary operation — versioned, diffable, recordable
 * offline and conflict-detected — and an EMF-free reader (the server, the browser) reads them by feature name.
 *
 * <h2>The {@code settings:} id namespace</h2>
 * Every element of the settings subtree has an id in the {@value #ID_PREFIX} namespace: the root is
 * {@code settings:root} and a rule is {@code settings:rule:<uuid>}. The note's "one parent hop" test for whether
 * an operation touches the subtree needs the base state to make that hop; a reserved namespace answers the same
 * question from the operation alone. That matters on the server, where {@link #touches} is asked before any state
 * is resolved, so the authorization check costs nothing on the commits it does not concern — which is all of them
 * until a project adopts settings. The invariant check ({@link SettingsInvariants}) refuses a settings-typed element
 * outside the namespace, so the namespace and the subtree cannot drift apart.
 *
 * <p>Lives in {@code model} so the transpiled browser engine, whose closure includes {@code model/**}, gets it
 * with the {@code Merger} that uses it.
 */
public final class Settings {

    private Settings() {
    }

    /** The well-known singleton settings root, beside the structure model's {@code structure:root}. */
    public static final ModelElementId SETTINGS_ROOT = ModelElementId.fromString("settings:root");

    /** The id namespace every element of the settings subtree lives in. */
    public static final String ID_PREFIX = "settings:";

    /** The id prefix of a {@value #FEATURE_RULE}: {@code settings:rule:<uuid>}. */
    public static final String RULE_ID_PREFIX = ID_PREFIX + "rule:";

    /** The settings metamodel's namespace URI, as {@code settings.ecore} declares it. */
    public static final String NS_URI = "http://www.humanfactor.com/ProjectSettings/1.0.0";

    /** The schema version a new settings root is created with. */
    public static final String CURRENT_SCHEMA_VERSION = "1.0.0";

    /** Element type of the settings root. */
    public static final String PROJECT_SETTINGS = "ProjectSettings";

    /** Element type of one per-feature rule. */
    public static final String FEATURE_RULE = "FeatureRule";

    // ProjectSettings features
    public static final String SCHEMA_VERSION = "schemaVersion";
    public static final String CONFLICT_POLICY = "conflictPolicy";
    public static final String RULES = "rules";

    // FeatureRule features
    public static final String FEATURE = "feature";
    public static final String ORDER = "order";
    public static final String KEY = "key";
    public static final String JOIN = "join";

    /** {@code ConflictPolicyKind}'s literals, one for one with the client kit's {@code ConflictPolicy}. */
    public static final List<String> CONFLICT_POLICIES = List.of("ASK", "KEEP_MINE", "KEEP_THEIRS", "LAST_WRITE_WINS");

    /** {@code OrderRule}'s literals: {@code IGNORE} relaxes a feature's soft index conflicts to none. */
    public static final List<String> ORDER_RULES = List.of("SIGNIFICANT", "IGNORE");

    /** {@code JoinKind}'s literals, one for one with the client kit's {@code RegisterJoin}. */
    public static final List<String> JOIN_KINDS = List.of("MAX", "MIN", "OR", "AND");

    /** The aspects of a rule that can be set, in the order a rule is described. */
    public static final List<String> RULE_ASPECTS = List.of(ORDER, KEY, JOIN);

    /** Whether {@code id} is in the settings namespace. */
    public static boolean isSettingsId(ModelElementId id) {
        return id != null && id.value().startsWith(ID_PREFIX);
    }

    /** A fresh rule id in the settings namespace. */
    public static ModelElementId newRuleId() {
        return ModelElementId.fromString(RULE_ID_PREFIX + ModelElementId.create().value());
    }

    /**
     * Whether {@code op} touches the settings subtree: it operates on a settings element, links to one, or creates
     * or deletes one (or an element carrying an edge to one), here or in any sub-operation.
     *
     * <p>Deliberately broad. The two callers — the server's {@code ADMIN} check and the merge's always-ask rule —
     * both fail safe when this over-reports: a commit that only points <em>at</em> a rule needs {@code ADMIN} it
     * arguably did not, and a decision that only links to one is put to a person. Under-reporting would let a
     * {@code WRITE} holder change how merges resolve, or an automatic policy settle a settings conflict.
     */
    public static boolean touches(AbstractOperation op) {
        if (op == null) {
            return false;
        }
        for (ModelElementId id : op.involvedModelElements()) {
            if (isSettingsId(id)) {
                return true;
            }
        }
        if (op instanceof CreateDeleteOperation createDelete) {
            for (ModelElement element : createDelete.elements()) {
                if (isSettingsId(element.id()) || pointsIntoSettings(element)) {
                    return true;
                }
            }
        }
        for (AbstractOperation sub : op.subOperations()) {
            if (touches(sub)) {
                return true;
            }
        }
        return false;
    }

    /** Whether any operation in {@code ops} {@linkplain #touches touches} the settings subtree. */
    public static boolean touchesAny(Collection<? extends AbstractOperation> ops) {
        for (AbstractOperation op : ops) {
            if (touches(op)) {
                return true;
            }
        }
        return false;
    }

    private static boolean pointsIntoSettings(ModelElement element) {
        for (Map.Entry<String, List<ModelElementId>> ref : element.allReferences().entrySet()) {
            for (ModelElementId target : ref.getValue()) {
                if (isSettingsId(target)) {
                    return true;
                }
            }
        }
        return false;
    }
}
