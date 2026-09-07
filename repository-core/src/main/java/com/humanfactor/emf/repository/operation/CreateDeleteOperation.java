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

    /**
     * Pinned to the value the JVM computed for this class before it declared one, so every operation already
     * persisted keeps decoding.
     *
     * <p>Not a formality. This class had no {@code serialVersionUID}, so its identity on the wire was a hash of its
     * own member signatures — and adding a single method silently changed it, which broke the golden-blob decode
     * that exists to catch exactly this. Every {@link AbstractOperation} is {@link java.io.Serializable} and reaches
     * durable storage through version snapshots and the pending log, so the class was one harmless-looking edit away
     * from making stored history unreadable, with nothing in the source to warn anyone.
     */
    private static final long serialVersionUID = -7404180254674208661L;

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

    /**
     * A whole-element wildcard for <b>every</b> element this operation carries, not only the representative one.
     *
     * <p>{@link #modelElementId()} names {@code elements.get(0)} because a single id is what that contract wants,
     * and the inherited default would therefore account for a deep delete's first element and silently ignore the
     * rest. A consumer reconciling observed writes against expected ones would then attribute the head of the tree
     * and blame something else for its children.
     *
     * <p>Wildcards throughout, because a create writes an element's attributes and references all at once and a
     * delete removes them all at once; there is no one feature either could name.
     */
    @Override
    public java.util.Set<FeatureTouch> involvedFeatures() {
        java.util.Set<FeatureTouch> touches = new java.util.LinkedHashSet<>();
        for (ModelElement e : elements) {
            touches.add(FeatureTouch.wholeElement(e.id()));
        }
        return touches;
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
