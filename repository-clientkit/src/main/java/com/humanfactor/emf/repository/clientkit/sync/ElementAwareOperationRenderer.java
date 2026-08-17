package com.humanfactor.emf.repository.clientkit.sync;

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
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * The element-aware {@link OperationRenderer} (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): renders each
 * operation as a human sentence — "Created Employee Jochen Krause", "Set name in Project Thunderstorm from 'Thunderbird'
 * to 'Thunderstorm'", "Unset advisor in Invoice 2013-456 from previous value Employee Maximilian Kögel" — resolving
 * element ids to names through a {@link NameResolver}. It is the semantic core the commit/update/merge/history trees
 * share (superseding {@code ConflictSurface.describe}); SWT-free and unit-tested, so the presentation layer just draws
 * the strings. Anything it does not model falls back to the {@link BasicOperationRenderer}.
 */
public final class ElementAwareOperationRenderer implements OperationRenderer {

    private final NameResolver names;
    private final OperationRenderer fallback = new BasicOperationRenderer();

    public ElementAwareOperationRenderer(NameResolver names) {
        this.names = Objects.requireNonNull(names, "names");
    }

    @Override
    public String label(AbstractOperation op) {
        if (op instanceof CreateDeleteOperation createDelete) {
            return createDeleteLabel(createDelete);
        }
        if (op instanceof AttributeOperation attribute) {
            return setLabel(attribute.featureName(), op.modelElementId(), attribute.oldValue(), attribute.newValue());
        }
        if (op instanceof SingleReferenceOperation reference) {
            return referenceLabel(reference.featureName(), op.modelElementId(), reference.oldValue(),
                    reference.newValue());
        }
        if (op instanceof MReferenceMoveOperation move) {
            return "Moved a value in " + move.featureName() + " of " + name(op.modelElementId());
        }
        if (op instanceof MAttributeMoveOperation move) {
            return "Moved a value in " + move.featureName() + " of " + name(op.modelElementId());
        }
        if (op instanceof FeatureMapMoveOperation move) {
            return "Moved a value in " + move.featureName() + " of " + name(op.modelElementId());
        }
        if (op instanceof MultiReferenceOperation multiRef) {
            String values = multiRef.values().stream().map(names::nameOf).collect(Collectors.joining(", "));
            return manyValuedLabel(multiRef.isAdd(), values, multiRef.featureName(), op.modelElementId());
        }
        if (op instanceof MultiAttributeOperation multiAttr) {
            String values = multiAttr.values().stream().map(this::value).collect(Collectors.joining(", "));
            return manyValuedLabel(multiAttr.isAdd(), values, multiAttr.featureName(), op.modelElementId());
        }
        if (op instanceof FeatureMapOperation featureMap) {
            return (featureMap.isAdd() ? "Added a value to " : "Removed a value from ")
                    + featureMap.featureName() + " in " + name(op.modelElementId());
        }
        if (op instanceof MapOperation map) {
            return "Changed " + map.featureName() + " in " + name(op.modelElementId());
        }
        if (op instanceof CompositeOperation) {
            return compositeLabel(op);
        }
        return fallback.label(op);
    }

    private String createDeleteLabel(CreateDeleteOperation op) {
        String verb = op.isDelete() ? "Deleted " : "Created ";
        List<ModelElement> elements = op.elements();
        String primary = elements.isEmpty() ? name(op.modelElementId()) : names.nameOf(elements.get(0).id());
        String more = elements.size() > 1 ? " (+" + (elements.size() - 1) + " more)" : "";
        return verb + primary + more;
    }

    private String setLabel(String feature, ModelElementId element, Object oldValue, Object newValue) {
        if (newValue == null) {
            return "Unset " + feature + " in " + name(element);
        }
        if (oldValue != null && !oldValue.equals(newValue)) {
            return "Set " + feature + " in " + name(element) + " from " + value(oldValue) + " to " + value(newValue);
        }
        return "Set " + feature + " in " + name(element) + " to " + value(newValue);
    }

    private String referenceLabel(String feature, ModelElementId element, ModelElementId oldValue,
            ModelElementId newValue) {
        if (newValue == null) {
            return oldValue == null
                    ? "Unset " + feature + " in " + name(element)
                    : "Unset " + feature + " in " + name(element) + " from previous value " + names.nameOf(oldValue);
        }
        return "Set " + feature + " in " + name(element) + " to " + names.nameOf(newValue);
    }

    private String manyValuedLabel(boolean add, String values, String feature, ModelElementId element) {
        return (add ? "Added " : "Removed ") + values + (add ? " to " : " from ") + feature + " in " + name(element);
    }

    private String compositeLabel(AbstractOperation op) {
        int leaves = OperationCounts.overall(op.subOperations());
        String changes = leaves + (leaves == 1 ? " change" : " changes");
        ModelElementId id = op.modelElementId();
        return id != null ? changes + " to " + name(id) : changes;
    }

    private String name(ModelElementId id) {
        return id == null ? "?" : names.nameOf(id);
    }

    /** Format a datatype value: strings quoted, null as "(none)", long values truncated. */
    private String value(Object raw) {
        if (raw == null) {
            return "(none)";
        }
        String text = raw instanceof String ? "'" + raw + "'" : String.valueOf(raw);
        return text.length() > 60 ? text.substring(0, 57) + "…" : text;
    }
}
