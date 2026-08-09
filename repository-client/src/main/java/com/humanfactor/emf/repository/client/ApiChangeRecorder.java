package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.editsession.SessionEditor;

import java.util.List;

/**
 * Default, metamodel-agnostic {@link ChangeRecorder}: edits go through this API, which
 * mutates the installed {@link ProjectSpace}'s model and records the matching operation
 * in one step. Each mutator reads the current value first, so recorded operations carry
 * the correct {@code oldValue} for reversibility (spec §4.2).
 *
 * <p>An EMF {@code NotificationChangeRecorder} produces the <i>same</i> operations
 * automatically from EMF notifications; this class makes the mechanism explicit and
 * unit-testable without an EMF runtime.
 */
public final class ApiChangeRecorder implements ChangeRecorder, SessionEditor {

    private ProjectSpace projectSpace;

    @Override
    public void install(ProjectSpace projectSpace) {
        this.projectSpace = projectSpace;
    }

    @Override
    public void uninstall() {
        this.projectSpace = null;
    }

    @Override
    public void beginComposite() {
        requireInstalled().beginComposite();
    }

    @Override
    public void endComposite() {
        requireInstalled().endComposite();
    }

    // ---- editing API (mutate + record) ----------------------------------------

    /** Creates an element (with its embedded contents) and records the create. */
    public void create(ModelElement element) {
        Project p = project();
        p.addElement(element);
        record(new CreateDeleteOperation(element, false));
    }

    /** Deletes an element and records the delete (embedding the removed state). */
    public void delete(ModelElementId id) {
        Project p = project();
        ModelElement element = p.element(id);
        if (element == null) {
            return;
        }
        ModelElement embedded = element.deepCopy();
        p.removeElement(id);
        record(new CreateDeleteOperation(embedded, true));
    }

    /** Sets an attribute and records the change with the previous value. */
    public void setAttribute(ModelElementId id, String feature, Object newValue) {
        ModelElement element = require(id);
        Object oldValue = element.getAttribute(feature);
        element.setAttribute(feature, newValue);
        record(new AttributeOperation(id, feature, oldValue, newValue));
    }

    /** Sets a single-valued reference and records the change with the previous target. */
    public void setSingleReference(ModelElementId id, String feature, ModelElementId newTarget) {
        ModelElement element = require(id);
        List<ModelElementId> ref = element.references(feature);
        ModelElementId oldTarget = ref.isEmpty() ? null : ref.get(0);
        ref.clear();
        if (newTarget != null) {
            ref.add(newTarget);
        }
        record(new SingleReferenceOperation(id, feature, oldTarget, newTarget));
    }

    /** Adds values to a multi-valued reference at {@code index} and records the add. */
    public void addToReference(ModelElementId id, String feature, int index, List<ModelElementId> values) {
        ModelElement element = require(id);
        List<ModelElementId> ref = element.references(feature);
        int i = Math.min(Math.max(index, 0), ref.size());
        ref.addAll(i, values);
        record(new MultiReferenceOperation(id, feature, true, i, values));
    }

    /** Removes a value from a multi-valued reference and records the remove at its index. */
    public void removeFromReference(ModelElementId id, String feature, ModelElementId value) {
        ModelElement element = require(id);
        List<ModelElementId> ref = element.references(feature);
        int index = ref.indexOf(value);
        if (index < 0) {
            return;
        }
        ref.remove(index);
        record(new MultiReferenceOperation(id, feature, false, index, List.of(value)));
    }

    /** Moves a value within an ordered multi-valued reference and records the move. */
    public void moveReference(ModelElementId id, String feature, ModelElementId value, int newIndex) {
        ModelElement element = require(id);
        List<ModelElementId> ref = element.references(feature);
        int oldIndex = ref.indexOf(value);
        if (oldIndex < 0) {
            return;
        }
        ref.remove(oldIndex);
        int i = Math.min(Math.max(newIndex, 0), ref.size());
        ref.add(i, value);
        record(new MReferenceMoveOperation(id, feature, value, oldIndex, i));
    }

    // ---- internals -------------------------------------------------------------

    private void record(AbstractOperation op) {
        requireInstalled().record(op);
    }

    private Project project() {
        return requireInstalled().project();
    }

    private ModelElement require(ModelElementId id) {
        ModelElement element = project().element(id);
        if (element == null) {
            throw new IllegalArgumentException("no such element: " + id);
        }
        return element;
    }

    private ProjectSpace requireInstalled() {
        if (projectSpace == null) {
            throw new IllegalStateException("recorder is not installed on a ProjectSpace");
        }
        return projectSpace;
    }
}
