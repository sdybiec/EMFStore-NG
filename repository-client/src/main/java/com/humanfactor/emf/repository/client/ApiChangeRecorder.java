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

import java.util.ArrayList;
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
 *
 * @apiNote Power / SPI layer. Prefer {@link com.humanfactor.emf.repository.client.workspace.WorkspaceProject#edit} —
 *          it installs and returns this recorder on the handle's project space, so you rarely construct one directly.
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

    /**
     * Deletes an element and records the delete (embedding the removed state). Following EMF's
     * {@code EcoreUtil.delete} contract, every reference elsewhere in the model that names the deleted element is
     * scrubbed first, so the delete never strands a dangling reference — the same operation sequence the EMF
     * {@code NotificationChangeRecorder} produces for a delete. When inbound references exist the whole thing is one
     * reversible {@link CompositeOperation} (scrubs, then the delete); with none, it stays a single delete op.
     */
    public void delete(ModelElementId id) {
        Project p = project();
        ModelElement element = p.element(id);
        if (element == null) {
            return;
        }
        List<InboundReference> inbound = inboundReferences(p, id);
        if (inbound.isEmpty()) {
            removeAndRecordDelete(p, element, id);
            return;
        }
        beginComposite();
        for (InboundReference ref : inbound) {
            while (project().element(ref.owner()).references(ref.feature()).contains(id)) {
                removeFromReference(ref.owner(), ref.feature(), id); // one occurrence per call; loop clears duplicates
            }
        }
        removeAndRecordDelete(p, element, id);
        endComposite();
    }

    private void removeAndRecordDelete(Project p, ModelElement element, ModelElementId id) {
        ModelElement embedded = element.deepCopy();
        p.removeElement(id);
        record(new CreateDeleteOperation(embedded, true));
    }

    /** An (owner, feature) pair whose reference list names some target — a single inbound edge to scrub. */
    private record InboundReference(ModelElementId owner, String feature) {}

    /** Every reference edge in the model that points at {@code target} (excluding {@code target}'s own outgoing refs). */
    private List<InboundReference> inboundReferences(Project p, ModelElementId target) {
        List<InboundReference> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (ownerId.equals(target)) {
                continue; // the deleted element's outgoing references go away with it
            }
            ModelElement owner = p.element(ownerId);
            for (var entry : owner.allReferences().entrySet()) {
                if (entry.getValue().contains(target)) {
                    edges.add(new InboundReference(ownerId, entry.getKey()));
                }
            }
        }
        return edges;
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

    /**
     * Adds values to a multi-valued reference at {@code index} and records the add. Multi-valued references are
     * <b>unique</b> — the same target may not appear twice, mirroring EMF's {@code EReference} {@code EList}
     * ({@code isUnique()} is always true for references). A value already present is therefore skipped (adding it is a
     * no-op, recorded as nothing), so a reference list never holds duplicates; only genuinely-absent values are added
     * and recorded. Multi-valued <i>attributes</i> are not constrained this way — an EMF attribute may be declared
     * non-unique, so their bag semantics (duplicates preserved) are kept.
     */
    public void addToReference(ModelElementId id, String feature, int index, List<ModelElementId> values) {
        ModelElement element = require(id);
        List<ModelElementId> ref = element.references(feature);
        List<ModelElementId> absent = new ArrayList<>(values.size());
        for (ModelElementId v : values) {
            if (!ref.contains(v) && !absent.contains(v)) {
                absent.add(v);
            }
        }
        if (absent.isEmpty()) {
            return; // every value is already present — a no-op on a unique reference
        }
        int i = Math.min(Math.max(index, 0), ref.size());
        ref.addAll(i, absent);
        record(new MultiReferenceOperation(id, feature, true, i, absent));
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
