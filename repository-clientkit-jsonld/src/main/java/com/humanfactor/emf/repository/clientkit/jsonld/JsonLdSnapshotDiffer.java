package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The <b>out-of-band snapshot differ</b> (ADR 0009) — the low-fidelity counterpart to {@link JsonLdEditor}. Where the
 * editor captures operations as they happen, this reconstructs them by comparing a <em>before</em> and <em>after</em>
 * {@link JsonLdDocument} (as re-read from an externally-edited {@code .jsonld} file, which emitted no operations). It
 * projects both through {@link JsonLdModelMapping} and diffs the two {@code Project}s element-by-element, keyed by
 * {@link ModelElementId} — i.e. by JSON-LD {@code @id}.
 *
 * <p><b>Sound, because matched by {@code @id}.</b> A named-{@code @id} node is matched by identity, not position, so a
 * reordered or reformatted file produces no spurious element churn and a real edit is attributed to the right node —
 * the property that makes this better than a text diff, and the reason ADR 0009 accepts JSON-LD (but not anonymous JSON)
 * for snapshot diffing. The blank-node caveat stands: a {@code _:label} matches across snapshots only while its label is
 * stable; a re-import that renumbers blanks cannot be matched (the inherent blank-node limitation).
 *
 * <p><b>Coarser than the editor, by design.</b> A changed many-valued feature is emitted as remove-all-then-add-all
 * rather than a minimal edit script, and a node whose {@code @type} changed is replaced (delete + create). The result
 * is still <em>correct</em> — applying it to the before-project reproduces the after-document exactly — just not
 * minimal; {@link ChangePackage#canonize()} compacts it. Only attribute, many-valued-attribute, and reference features
 * are diffed (the representations the JSON-LD mapper produces); EMF-only map / feature-map features are not.
 */
public final class JsonLdSnapshotDiffer {

    private JsonLdSnapshotDiffer() {
    }

    /** Diffs two JSON-LD snapshots (projected through {@code mapper}) into the change package that transforms before → after. */
    public static ChangePackage diff(JsonLdModelMapping mapper, JsonLdDocument before, JsonLdDocument after,
                                     LogMessage logMessage) {
        return new ChangePackage(diff(mapper.toProject(before), mapper.toProject(after)), logMessage);
    }

    /** Diffs two projects into the change package that transforms {@code before} into {@code after}. */
    public static ChangePackage diff(Project before, Project after, LogMessage logMessage) {
        return new ChangePackage(diff(before, after), logMessage);
    }

    /**
     * The operations that transform {@code before} into {@code after}: creates for new elements, per-element feature
     * edits for common ones, deletes for gone ones (in that order).
     */
    public static List<AbstractOperation> diff(Project before, Project after) {
        Set<ModelElementId> beforeIds = ids(before);
        Set<ModelElementId> afterIds = ids(after);

        List<AbstractOperation> creates = new ArrayList<>();
        List<AbstractOperation> modifications = new ArrayList<>();
        List<AbstractOperation> deletes = new ArrayList<>();

        for (ModelElementId id : afterIds) {
            if (beforeIds.contains(id)) {
                diffElement(before.element(id), after.element(id), modifications);
            } else {
                creates.add(new CreateDeleteOperation(after.element(id), false));
            }
        }
        for (ModelElementId id : beforeIds) {
            if (!afterIds.contains(id)) {
                deletes.add(new CreateDeleteOperation(before.element(id), true));
            }
        }

        List<AbstractOperation> operations = new ArrayList<>(creates.size() + modifications.size() + deletes.size());
        operations.addAll(creates);       // created elements arrive fully-formed (their own attributes/references)...
        operations.addAll(modifications);  // ...then common elements are edited feature-by-feature...
        operations.addAll(deletes);        // ...then gone elements are removed
        return operations;
    }

    /** Diffs one common element's features. A {@code @type} change replaces the element (delete + create). */
    private static void diffElement(ModelElement before, ModelElement after, List<AbstractOperation> out) {
        ModelElementId id = after.id();
        if (!Objects.equals(before.type(), after.type())) {
            out.add(new CreateDeleteOperation(before, true));
            out.add(new CreateDeleteOperation(after, false));
            return;
        }
        for (String feature : union(before.attributes().keySet(), after.attributes().keySet())) {
            Object oldValue = before.getAttribute(feature);
            Object newValue = after.getAttribute(feature);
            if (!Objects.equals(oldValue, newValue)) {
                out.add(new AttributeOperation(id, feature, oldValue, newValue));
            }
        }
        for (String feature : union(before.allMultiAttributes().keySet(), after.allMultiAttributes().keySet())) {
            List<Object> oldValues = before.allMultiAttributes().getOrDefault(feature, List.of());
            List<Object> newValues = after.allMultiAttributes().getOrDefault(feature, List.of());
            if (!oldValues.equals(newValues)) {
                if (!oldValues.isEmpty()) {
                    out.add(new MultiAttributeOperation(id, feature, false, 0, new ArrayList<>(oldValues)));
                }
                if (!newValues.isEmpty()) {
                    out.add(new MultiAttributeOperation(id, feature, true, 0, new ArrayList<>(newValues)));
                }
            }
        }
        for (String feature : union(before.allReferences().keySet(), after.allReferences().keySet())) {
            List<ModelElementId> oldRefs = before.allReferences().getOrDefault(feature, List.of());
            List<ModelElementId> newRefs = after.allReferences().getOrDefault(feature, List.of());
            if (!oldRefs.equals(newRefs)) {
                if (!oldRefs.isEmpty()) {
                    out.add(new MultiReferenceOperation(id, feature, false, 0, new ArrayList<>(oldRefs)));
                }
                if (!newRefs.isEmpty()) {
                    out.add(new MultiReferenceOperation(id, feature, true, 0, new ArrayList<>(newRefs)));
                }
            }
        }
    }

    private static Set<ModelElementId> ids(Project project) {
        Set<ModelElementId> ids = new LinkedHashSet<>();
        project.elementIds().forEach(ids::add);
        return ids;
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> all = new LinkedHashSet<>(a);
        all.addAll(b);
        return all;
    }
}
