package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdEditor;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Datatype;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.EnumType;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.validate.Violation;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * A schema-aware, <b>fail-fast</b> editing facade over a neutral {@link JsonLdEditor} for Rubric-governed models
 * (ADR 0013's edit-time guards). Each guarded edit is checked against the {@link Rubric} <em>before</em> it is applied,
 * so an edit that would violate the schema is <b>rejected</b> ({@link RubricEditException}) and never happens — the
 * best UX, since the author is told at the point of the mistake rather than at commit or merge. The neutral editor is
 * left untouched (plain JSON-LD editing is unaffected); this wrapper adds the schema knowledge.
 *
 * <p>The guards generalize the reference-uniqueness dedup to the other per-feature constraints:
 * <ul>
 *   <li><b>enum / datatype pattern</b> — an attribute value must be a declared enum literal / match the datatype's
 *       pattern (reject);</li>
 *   <li><b>reference type + existence</b> — a reference target must exist and (for a locally-declared target class) be
 *       a kind of it (reject a dangling or wrongly-typed target);</li>
 *   <li><b>upper multiplicity</b> — an add that would push a multi-valued feature past its {@code upper} bound is
 *       rejected (fail-fast; at ingress the {@link RubricNormalizer} clamps instead, since bulk external data is
 *       repaired rather than refused);</li>
 *   <li><b>reference and unique-attribute uniqueness</b> — a duplicate add to a unique reference (always) or to an
 *       attribute declared {@code unique} is <b>normalized</b> (skipped), not rejected, and does not count toward the
 *       upper bound; a non-unique attribute is a bag and admits duplicates.</li>
 * </ul>
 *
 * <p><b>Scope, and the two halves of it that differ.</b> Guards apply to edits made <em>through this facade</em> on
 * features of a locally-declared class; an unknown type or undeclared feature passes through unguarded (lenient, like
 * the lift and validator). A direct model mutation is not guarded here and cannot be — a guard has to run before the
 * edit, and this facade never saw it. The pre-commit gate and the server trust boundary remain the backstops for
 * <em>validity</em>.
 *
 * <p>What is no longer true is that such an edit goes <em>unnoticed</em>. It used to: the underlying
 * {@link JsonLdEditor} records at the API, a {@code Project} notifies nobody, and so a bypassing edit was invisible
 * rather than merely unguarded — the change package came back well-formed and describing a model that no longer
 * existed. The editor now checks that replaying what it recorded reproduces what is actually there, and refuses to
 * package a session it cannot account for ({@code UnrecordedChangeException}). So a bypass is still unguarded and is
 * no longer silent, which are different problems with different remedies.
 *
 * <p>{@code required}/lower-bound checks on removal, and built-in datatype typing, are follow-ons; the wrapped
 * {@link #editor()} is the escape hatch for unguarded edits, and edits made through it are still recorded.
 */
public final class RubricEditor {

    private final Rubric rubric;
    private final JsonLdEditor editor;

    private RubricEditor(Rubric rubric, JsonLdEditor editor) {
        this.rubric = rubric;
        this.editor = editor;
    }

    /** A fail-fast editor guarding {@code editor}'s edits against {@code rubric}. */
    public static RubricEditor over(Rubric rubric, JsonLdEditor editor) {
        return new RubricEditor(rubric, editor);
    }

    /** The wrapped neutral editor — the change-package builder, and the escape hatch for unguarded edits. */
    public JsonLdEditor editor() {
        return editor;
    }

    /** The live project being edited. */
    public Project project() {
        return editor.project();
    }

    // ---- guarded edits ---------------------------------------------------------------------------------------------

    /** Sets a single-valued datatype attribute, rejecting a value outside a declared enum or datatype pattern. */
    public void setAttribute(String nodeId, String feature, Object value) {
        attributeFeature(nodeId, feature).ifPresent(a -> {
            rejectIfReadOnly(nodeId, a.name(), a.readOnly());
            checkAttributeValue(nodeId, a, value);
        });
        editor.setLiteral(nodeId, feature, value);
    }

    /**
     * Adds a value to a multi-valued datatype attribute, rejecting a bad value or an add past the upper bound. When the
     * attribute is declared {@code unique}, a duplicate value is <b>normalized</b> away (skipped, a no-op) and does not
     * count toward the upper bound — the attribute mirror of {@link #addReference} on a unique reference; a non-unique
     * attribute (a bag) always adds.
     */
    public void addToAttribute(String nodeId, String feature, Object value) {
        Optional<Attribute> declared = attributeFeature(nodeId, feature);
        if (declared.isPresent()) {
            Attribute a = declared.get();
            rejectIfReadOnly(nodeId, a.name(), a.readOnly());
            checkAttributeValue(nodeId, a, value);
            ModelElement owner = editor.node(nodeId);
            List<Object> current = owner == null ? List.of() : owner.attributeValues(feature);
            if (a.unique() && current.contains(value)) {
                return; // already a member of the set — a no-op on a unique attribute (normalize, don't reject)
            }
            rejectIfOverUpper(nodeId, feature, current.size(), a.upper());
        }
        editor.addLiteral(nodeId, feature, value);
    }

    /** Sets a single-valued reference, rejecting a dangling or wrongly-typed target. */
    public void setReference(String nodeId, String feature, String targetId) {
        referenceFeature(nodeId, feature).ifPresent(r -> {
            rejectIfReadOnly(nodeId, r.name(), r.readOnly());
            checkReferenceTarget(nodeId, r, targetId);
        });
        editor.setReference(nodeId, feature, targetId);
    }

    /**
     * Adds a target to a multi-valued reference. A dangling or wrongly-typed target is rejected; an add past the upper
     * bound is rejected; a duplicate target is normalized away by the delegate (dedup) and does not count toward the
     * bound.
     */
    public void addReference(String nodeId, String feature, String targetId) {
        referenceFeature(nodeId, feature).ifPresent(r -> {
            rejectIfReadOnly(nodeId, r.name(), r.readOnly());
            checkReferenceTarget(nodeId, r, targetId); // existence + type (throws before we look at multiplicity)
            ModelElement owner = editor.node(nodeId);
            ModelElement target = editor.node(targetId);
            List<ModelElementId> current = owner == null ? List.of() : owner.references(feature);
            boolean alreadyPresent = target != null && current.contains(target.id());
            if (!alreadyPresent) { // a duplicate would be deduped, not added — don't count it toward the bound
                rejectIfOverUpper(nodeId, feature, current.size(), r.upper());
            }
        });
        editor.addReference(nodeId, feature, targetId); // delegate dedups a duplicate (normalize)
    }

    /**
     * Moves a node into {@code newOwnerId}'s {@code newPredicate}, rejecting a destination the schema does not allow.
     *
     * <h2>The guard the neutral editor structurally cannot make</h2>
     * {@link JsonLdEditor#move} is metamodel-agnostic: it moves a reference edge and rewrites the ownership
     * back-pointer to match, and it has no way to ask whether the destination feature <em>owns</em> what it points
     * at. A generic JSON-LD document carries no schema, which is exactly why Rubric records ownership per element in
     * the first place.
     *
     * <p>So moving a node into a plain <b>cross-reference</b> is well-formed to the neutral editor and wrong: the
     * node would come out claiming {@code @vellum:owner} through a feature that does not own it, and every reader of
     * that claim — the delete cascade, {@code RubricContainmentPolicy}, the containment invariants — would take a
     * cross-link for a container. This facade has the rubric and can say so before the edit rather than after.
     *
     * <p>The other three guards are the ones the neighbouring methods apply, aimed at the destination: a
     * {@code readOnly} destination feature is not editable through this seam; the moved node must be a kind of the
     * destination's declared type; and the destination must have room under its {@code upper} bound. The
     * <em>source</em> feature's lower bound is not checked, which is the same follow-on this class already records
     * for removal — moving the last chapter out of a book that requires one is not refused here.
     */
    public void move(String nodeId, String newOwnerId, String newPredicate) {
        referenceFeature(newOwnerId, newPredicate).ifPresent(r -> {
            rejectIfReadOnly(newOwnerId, r.name(), r.readOnly());
            if (!r.containment()) {
                throw reject("not-containment", newOwnerId, r.name(),
                        "feature '" + r.name() + "' is a cross-reference, so it cannot own '" + nodeId + "'; a move "
                                + "rewrites the node's recorded owner, and a node owned through a non-containment "
                                + "feature would be read as contained by everything that points at it");
            }
            checkReferenceTarget(newOwnerId, r, nodeId); // the moved node is the target of the destination feature
            ModelElement owner = editor.node(newOwnerId);
            ModelElement moved = editor.node(nodeId);
            List<ModelElementId> current = owner == null ? List.of() : owner.references(newPredicate);
            if (moved == null || !current.contains(moved.id())) { // already there is a no-op, not an add
                rejectIfOverUpper(newOwnerId, newPredicate, current.size(), r.upper());
            }
        });
        editor.move(nodeId, newOwnerId, newPredicate);
    }

    // ---- guards ----------------------------------------------------------------------------------------------------

    /**
     * A {@code readOnly} feature is computed or owned elsewhere, so an edit to it is a caller mistake rather than
     * something to repair. Rejected pre-share, the posture ADR 0013 assigns to the edit seam.
     */
    private void rejectIfReadOnly(String nodeId, String feature, boolean readOnly) {
        if (readOnly) {
            throw reject("read-only", nodeId, feature,
                    "feature '" + feature + "' is declared readOnly, so it cannot be edited through this seam");
        }
    }

    private void checkAttributeValue(String nodeId, Attribute a, Object value) {
        if (value == null) {
            return;
        }
        EnumType enumType = rubric.enums().get(a.type());
        if (enumType != null && !enumType.accepts(value)) {
            throw reject("enum-membership", nodeId, a.name(),
                    "value '" + value + "' is not a literal of enum '" + a.type() + "' " + enumType.literals()
                            + (enumType.lexical().isEmpty() ? "" : " (wire spellings " + enumType.lexical() + ")"));
        }
        Datatype datatype = rubric.datatypes().get(a.type());
        if (datatype != null && datatype.pattern() != null
                && !safeMatches(datatype.pattern(), String.valueOf(value))) {
            throw reject("pattern", nodeId, a.name(),
                    "value '" + value + "' does not match pattern /" + datatype.pattern() + "/ of '" + a.type() + "'");
        }
    }

    private void checkReferenceTarget(String nodeId, Reference r, String targetId) {
        ModelElement target = editor.node(targetId);
        if (target == null) {
            throw reject("dangling-reference", nodeId, r.name(), "references absent element '" + targetId + "'");
        }
        String declared = localName(r.type());
        String actual = localName(target.type());
        if (rubric.clazz(declared).isPresent() && rubric.clazz(actual).isPresent()
                && !rubric.isKindOf(actual, declared)) {
            throw reject("type-mismatch", nodeId, r.name(),
                    "target '" + targetId + "' is a '" + actual + "', not a '" + declared + "'");
        }
    }

    private void rejectIfOverUpper(String nodeId, String feature, int current, int upper) {
        if (upper >= 0 && current >= upper) {
            throw reject("multiplicity", nodeId, feature,
                    "already holds " + current + " value(s); the feature allows at most " + upper);
        }
    }

    // ---- resolution ------------------------------------------------------------------------------------------------

    private Optional<Attribute> attributeFeature(String nodeId, String feature) {
        return feature(nodeId, feature).filter(f -> f instanceof Attribute).map(f -> (Attribute) f);
    }

    private Optional<Reference> referenceFeature(String nodeId, String feature) {
        return feature(nodeId, feature).filter(f -> f instanceof Reference).map(f -> (Reference) f);
    }

    /** The declared feature of {@code nodeId}'s (locally-resolved) class, or empty — unguarded when unknown. */
    private Optional<Feature> feature(String nodeId, String feature) {
        ModelElement owner = editor.node(nodeId);
        return owner == null ? Optional.empty() : rubric.feature(localName(owner.type()), feature);
    }

    private static RubricEditException reject(String code, String elementId, String feature, String message) {
        return new RubricEditException(Violation.feature(code, elementId, feature, message));
    }

    private static boolean safeMatches(String regex, String value) {
        try {
            return Pattern.matches(regex, value);
        } catch (RuntimeException e) {
            return true; // a malformed datatype pattern is a grammar defect, not this edit's fault — do not block it
        }
    }

    private static String localName(String type) {
        if (type == null) {
            return null;
        }
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }
}
