package com.humanfactor.emf.repository.operation;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;
import java.util.Objects;

/**
 * Creates ({@code isDelete == false}) or deletes ({@code isDelete == true}) an element
 * together with its contents (spec §4.2). The affected element and its containment
 * subtree are embedded in the operation so the change is fully reversible.
 *
 * <p>The embedded elements are deep-copied on construction and on apply, so the
 * operation never aliases live project state.
 */
public final class CreateDeleteOperation extends AbstractOperation {

    private final List<ModelElement> elements;
    private final boolean isDelete;

    public CreateDeleteOperation(ModelElement element, boolean isDelete) {
        this(List.of(element), isDelete);
    }

    public CreateDeleteOperation(List<ModelElement> elements, boolean isDelete) {
        if (elements.isEmpty()) {
            throw new IllegalArgumentException("CreateDeleteOperation needs at least one element");
        }
        this.elements = java.util.Collections.unmodifiableList(
                elements.stream().map(ModelElement::deepCopy).collect(java.util.stream.Collectors.toList()));
        this.isDelete = isDelete;
    }

    public boolean isDelete() {
        return isDelete;
    }

    /** Defensive deep copies of the embedded element(s). */
    public List<ModelElement> elements() {
        return java.util.Collections.unmodifiableList(
                elements.stream().map(ModelElement::deepCopy).collect(java.util.stream.Collectors.toList()));
    }

    @Override
    public ModelElementId modelElementId() {
        return elements.get(0).id();
    }

    @Override
    public void apply(Project project) {
        if (isDelete) {
            for (ModelElement e : elements) {
                project.removeElement(e.id());
            }
        } else {
            for (ModelElement e : elements) {
                project.addElement(e.deepCopy());
            }
        }
    }

    @Override
    public CreateDeleteOperation reverse() {
        return new CreateDeleteOperation(elements, !isDelete);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CreateDeleteOperation c
                && c.isDelete == isDelete
                && c.elements.equals(elements);
    }

    @Override
    public int hashCode() {
        return Objects.hash(isDelete, elements);
    }

    @Override
    public String toString() {
        return (isDelete ? "Delete(" : "Create(") + modelElementId()
                + (elements.size() > 1 ? " +" + (elements.size() - 1) + " contained" : "") + ")";
    }
}
