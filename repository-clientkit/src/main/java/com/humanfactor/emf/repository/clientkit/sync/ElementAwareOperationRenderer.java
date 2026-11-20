package com.humanfactor.emf.repository.clientkit.sync;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The element-aware {@link OperationRenderer} (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): renders each
 * operation as a human sentence — "Created Employee Jochen Krause", "Set name in Project Thunderstorm from 'Thunderbird'
 * to 'Thunderstorm'", "Unset advisor in Invoice 2013-456 from previous value Employee Maximilian Kögel" — resolving
 * element ids to names through a {@link NameResolver}. It is the semantic core the commit/update/merge/history trees
 * share (superseding {@code ConflictSurface.describe}); SWT-free and unit-tested, so the presentation layer just draws
 * the strings. Anything it does not model falls back to the {@link BasicOperationRenderer}.
 *
 * <p><b>Every sentence says what the operation holds.</b> Moves used to read "Moved a value in writers of …", a
 * feature-map add "Added a value to books in …", a map edit "Changed properties in …", a reparent fell back to its class
 * name and an id, and a composite dropped the label its EMF command gave it. Each operation already carries the value
 * that moved, the positions, the feature-map member, the key, the old and new parent, and the command's label; they
 * are all said now. Feature names and datatype values go through the resolver too ({@link NameResolver#featureName},
 * {@link NameResolver#valueText}), so a metamodel with EMF.Edit item providers reads "Birth Year", not
 * {@code birthYear}, when the host has installed its {@link ElementLabeller}.
 */
public final class ElementAwareOperationRenderer implements OperationRenderer {

    /** How many values of a many-valued add or remove are named before the rest are counted. */
    static final int NAMED_VALUES = 3;

    private final NameResolver names;
    private final OperationRenderer fallback = new BasicOperationRenderer();

    public ElementAwareOperationRenderer(NameResolver names) {
        this.names = Objects.requireNonNull(names, "names");
    }

    @Override
    public String label(AbstractOperation op) {
        ModelElementId owner = op.modelElementId();
        if (op instanceof CreateDeleteOperation createDelete) {
            return createDeleteLabel(createDelete);
        }
        if (op instanceof ReparentOperation reparent) {
            return reparentLabel(reparent);
        }
        if (op instanceof AttributeOperation attribute) {
            return setLabel(attribute.featureName(), owner, attribute.oldValue(), attribute.newValue());
        }
        if (op instanceof SingleReferenceOperation reference) {
            return referenceLabel(reference.featureName(), owner, reference.oldValue(), reference.newValue());
        }
        if (op instanceof MReferenceMoveOperation move) {
            return moveLabel(names.nameOf(move.value()), move.featureName(), owner, move.oldIndex(), move.newIndex());
        }
        if (op instanceof MAttributeMoveOperation move) {
            return moveLabel(value(owner, move.featureName(), move.value()), move.featureName(), owner,
                    move.oldIndex(), move.newIndex());
        }
        if (op instanceof FeatureMapMoveOperation move) {
            return moveLabel(entry(owner, move.entry()), move.featureName(), owner, move.oldIndex(), move.newIndex());
        }
        if (op instanceof MultiReferenceOperation multiRef) {
            List<String> values = multiRef.values().stream().map(names::nameOf).toList();
            return manyValuedLabel(multiRef.isAdd(), values, multiRef.featureName(), owner);
        }
        if (op instanceof MultiAttributeOperation multiAttr) {
            List<String> values = multiAttr.values().stream()
                    .map(raw -> value(owner, multiAttr.featureName(), raw)).toList();
            return manyValuedLabel(multiAttr.isAdd(), values, multiAttr.featureName(), owner);
        }
        if (op instanceof FeatureMapOperation featureMap) {
            // The member feature, not the group: the editor shows a borrowed book under "Borrowed Books".
            FeatureMapEntry entry = featureMap.entry();
            return (featureMap.isAdd() ? "Added " : "Removed ") + entry(owner, entry)
                    + (featureMap.isAdd() ? " to " : " from ") + feature(owner, entry.feature()) + " in " + name(owner);
        }
        if (op instanceof MapOperation map) {
            return mapLabel(map, owner);
        }
        if (op instanceof CompositeOperation composite) {
            return compositeLabel(composite);
        }
        return fallback.label(op);
    }

    private String createDeleteLabel(CreateDeleteOperation op) {
        String verb = op.isDelete() ? "Deleted " : "Created ";
        List<ModelElement> elements = op.elements();
        String primary = elements.isEmpty() ? name(op.modelElementId()) : names.nameOf(elements.get(0).id());
        int more = elements.size() - 1;
        return verb + primary + (more > 0 ? " and " + more + (more == 1 ? " more element" : " more elements") : "");
    }

    private String reparentLabel(ReparentOperation op) {
        String from = feature(op.oldParent(), op.oldFeature());
        String to = feature(op.newParent(), op.newFeature());
        String child = name(op.child());
        if (op.oldParent().equals(op.newParent())) {
            return "Moved " + child + " from " + from + " to " + to + " of " + name(op.newParent());
        }
        return "Moved " + child + " from " + from + " of " + name(op.oldParent()) + " to " + to + " of "
                + name(op.newParent());
    }

    private String setLabel(String feature, ModelElementId element, Object oldValue, Object newValue) {
        String shown = feature(element, feature);
        if (newValue == null) {
            return "Unset " + shown + " in " + name(element);
        }
        if (oldValue != null && !oldValue.equals(newValue)) {
            return "Set " + shown + " in " + name(element) + " from " + value(element, feature, oldValue) + " to "
                    + value(element, feature, newValue);
        }
        return "Set " + shown + " in " + name(element) + " to " + value(element, feature, newValue);
    }

    private String referenceLabel(String feature, ModelElementId element, ModelElementId oldValue,
            ModelElementId newValue) {
        String shown = feature(element, feature);
        if (newValue == null) {
            return oldValue == null
                    ? "Unset " + shown + " in " + name(element)
                    : "Unset " + shown + " in " + name(element) + " from previous value " + names.nameOf(oldValue);
        }
        return "Set " + shown + " in " + name(element) + " to " + names.nameOf(newValue);
    }

    /** Positions are counted from one, as a person counts rows. */
    private String moveLabel(String moved, String feature, ModelElementId element, int from, int to) {
        return "Moved " + moved + " in " + feature(element, feature) + " of " + name(element)
                + " from position " + (from + 1) + " to " + (to + 1);
    }

    private String manyValuedLabel(boolean add, List<String> values, String feature, ModelElementId element) {
        String named = String.join(", ", values.subList(0, Math.min(values.size(), NAMED_VALUES)));
        int rest = values.size() - NAMED_VALUES;
        String all = rest > 0 ? named + " and " + rest + " more" : named;
        return (add ? "Added " : "Removed ") + all + (add ? " to " : " from ") + feature(element, feature) + " in "
                + name(element);
    }

    private String mapLabel(MapOperation map, ModelElementId owner) {
        String key = map.key() instanceof ModelElementId id ? names.nameOf(id) : value(owner, map.featureName(), map.key());
        String where = feature(owner, map.featureName()) + " of " + name(owner);
        if (map.newValue() == null) {
            return "Removed " + key + " from " + where;
        }
        if (map.oldValue() == null) {
            return "Set " + key + " in " + where + " to " + mapValue(owner, map.featureName(), map.newValue());
        }
        return "Changed " + key + " in " + where + " from " + mapValue(owner, map.featureName(), map.oldValue()) + " to "
                + mapValue(owner, map.featureName(), map.newValue());
    }

    /**
     * The command's own label, when it gave one, before what the command did: "Drag and Drop: Moved Writer … from
     * position 1 to 4". What it did is its principal change, the first create or delete, else the first reparent, else
     * the first change, with a count of the rest; expanding the row shows each of them.
     */
    private String compositeLabel(CompositeOperation op) {
        List<AbstractOperation> leaves = new ArrayList<>();
        collectLeaves(op.subOperations(), leaves);
        String summary;
        if (leaves.isEmpty()) {
            summary = "No changes";
        } else {
            AbstractOperation principal = principal(leaves);
            int rest = leaves.size() - 1;
            summary = label(principal) + (rest > 0 ? " and " + rest + (rest == 1 ? " more change" : " more changes") : "");
        }
        String commandLabel = op.label();
        return commandLabel != null && !commandLabel.isBlank() ? commandLabel + ": " + summary : summary;
    }

    private static AbstractOperation principal(List<AbstractOperation> leaves) {
        for (AbstractOperation leaf : leaves) {
            if (leaf instanceof CreateDeleteOperation) {
                return leaf;
            }
        }
        for (AbstractOperation leaf : leaves) {
            if (leaf instanceof ReparentOperation) {
                return leaf;
            }
        }
        return leaves.get(0);
    }

    private static void collectLeaves(List<AbstractOperation> ops, List<AbstractOperation> into) {
        for (AbstractOperation op : ops) {
            if (op.subOperations().isEmpty()) {
                into.add(op);
            } else {
                collectLeaves(op.subOperations(), into);
            }
        }
    }

    private String name(ModelElementId id) {
        return id == null ? "?" : names.nameOf(id);
    }

    /** A feature's display name, asked of the resolver with the owning element's type. */
    private String feature(ModelElementId owner, String feature) {
        return names.featureName(owner == null ? null : names.typeOf(owner), feature);
    }

    private String entry(ModelElementId owner, FeatureMapEntry entry) {
        return entry.isReference() ? names.nameOf(entry.value().reference())
                : value(owner, entry.feature(), entry.value().datatype());
    }

    private String mapValue(ModelElementId owner, String feature, MapValue value) {
        return value.isReference() ? names.nameOf(value.reference()) : value(owner, feature, value.datatype());
    }

    /**
     * A datatype value: the resolver's text when it has one (an enumeration literal's name), else strings quoted, null
     * as "(none)", and anything long truncated.
     */
    private String value(ModelElementId owner, String feature, Object raw) {
        if (raw == null) {
            return "(none)";
        }
        String shown = names.valueText(owner == null ? null : names.typeOf(owner), feature, raw);
        String text = shown != null ? shown : raw instanceof String ? "'" + raw + "'" : String.valueOf(raw);
        return text.length() > 60 ? text.substring(0, 57) + "…" : text;
    }
}
