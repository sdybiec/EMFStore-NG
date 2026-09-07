package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.editsession.SessionEditor;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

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

    /** Nesting depth, not a flag — see {@link ChangeRecorder#suspend()}. */
    private int suspendDepth;
    private long droppedWhileSuspended;
    private java.util.function.Consumer<AbstractOperation> droppedSink;

    private Supplier<ProjectSpace> projectSpace;

    @Override
    public void install(Supplier<ProjectSpace> projectSpace) {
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
     * {@code NotificationChangeRecorder} produces for a delete. When inbound edges exist the whole thing is one
     * reversible {@link CompositeOperation} (scrubs, then the delete); with none, it stays a single delete op.
     *
     * <p><b>"Every reference" means all three kinds this model has.</b> This scrub previously walked
     * {@code allReferences()} only, so deleting an element held by a feature map or a keyed map recorded a bare
     * delete and left the holder pointing at something no longer there. Nothing reported it: the constraint that
     * exists to catch dangling edges was blind to the same three paths, so the two gaps masked each other and a
     * single-user, non-concurrent, perfectly well-behaved delete produced a dangling reference that the system
     * declared clean, then shipped to the server (which does not check) and on to every replica.
     */
    public void delete(ModelElementId id) {
        Project p = project();
        ModelElement element = p.element(id);
        if (element == null) {
            return;
        }
        List<InboundReference> inbound = inboundReferences(p, id);
        List<InboundFeatureMap> inboundMapEntries = inboundFeatureMaps(p, id);
        List<InboundMapEntry> inboundKeyed = inboundMapEntries(p, id);
        if (inbound.isEmpty() && inboundMapEntries.isEmpty() && inboundKeyed.isEmpty()) {
            removeAndRecordDelete(p, element, id);
            return;
        }
        beginComposite();
        for (InboundReference ref : inbound) {
            while (project().element(ref.owner()).references(ref.feature()).contains(id)) {
                removeFromReference(ref.owner(), ref.feature(), id); // one occurrence per call; loop clears duplicates
            }
        }
        // Highest index first: removing at an index shifts everything after it, so descending order keeps the
        // indices recorded in each operation valid against the state that operation is applied to.
        for (InboundFeatureMap fm : inboundMapEntries) {
            removeFromFeatureMap(fm.owner(), fm.feature(), fm.index(), fm.entry());
        }
        for (InboundMapEntry me : inboundKeyed) {
            removeFromMap(me.owner(), me.feature(), me.key(), me.oldValue());
        }
        removeAndRecordDelete(p, element, id);
        endComposite();
    }

    /** Removes one feature-map entry at a known index and records the reversible remove. */
    private void removeFromFeatureMap(ModelElementId owner, String feature, int index, FeatureMapEntry entry) {
        List<FeatureMapEntry> entries = require(owner).featureMap(feature);
        if (index < 0 || index >= entries.size() || !entries.get(index).equals(entry)) {
            return;
        }
        entries.remove(index);
        record(new FeatureMapOperation(owner, feature, false, index, entry));
    }

    /** Removes one keyed-map entry and records the reversible remove (new value {@code null} ⇒ key absent after). */
    private void removeFromMap(ModelElementId owner, String feature, Object key, MapValue oldValue) {
        Map<Object, MapValue> values = require(owner).mapValues(feature);
        if (!values.containsKey(key)) {
            return;
        }
        values.remove(key);
        record(new MapOperation(owner, feature, key, oldValue, null));
    }

    private void removeAndRecordDelete(Project p, ModelElement element, ModelElementId id) {
        ModelElement embedded = element.deepCopy();
        p.removeElement(id);
        record(new CreateDeleteOperation(embedded, true));
    }

    /** An (owner, feature) pair whose reference list names some target — a single inbound edge to scrub. */
    private record InboundReference(ModelElementId owner, String feature) {}

    /** A feature-map entry, at its index, whose value references the target. */
    private record InboundFeatureMap(ModelElementId owner, String feature, int index, FeatureMapEntry entry) {}

    /** A keyed-map entry whose key *or* value references the target. */
    private record InboundMapEntry(ModelElementId owner, String feature, Object key, MapValue oldValue) {}

    /**
     * Every plain reference edge that points at {@code target} (excluding {@code target}'s own outgoing refs).
     *
     * <p>This used to be the whole scrub, under a comment claiming it found "every reference edge in the model".
     * It found one of the three kinds this model has. See {@link #inboundFeatureMaps} and {@link #inboundMapEntries}.
     */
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

    /**
     * Feature-map entries pointing at {@code target}, **highest index first** so that removing them in order keeps
     * every recorded index valid: a `FeatureMapOperation` names the index it removed at, and removing a lower index
     * first would shift the ones after it.
     */
    private List<InboundFeatureMap> inboundFeatureMaps(Project p, ModelElementId target) {
        List<InboundFeatureMap> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (ownerId.equals(target)) {
                continue;
            }
            ModelElement owner = p.element(ownerId);
            for (var feature : owner.allFeatureMaps().entrySet()) {
                List<FeatureMapEntry> entries = feature.getValue();
                for (int i = entries.size() - 1; i >= 0; i--) {
                    FeatureMapEntry entry = entries.get(i);
                    if (entry.isReference() && target.equals(entry.value().reference())) {
                        edges.add(new InboundFeatureMap(ownerId, feature.getKey(), i, entry));
                    }
                }
            }
        }
        return edges;
    }

    /**
     * Keyed-map entries pointing at {@code target} — through the value, or through the **key** itself, since this
     * model permits {@code ModelElementId} keys (EMF {@code EObject} keys). The key case is the one that does not
     * look like a reference at a glance, and it dangles exactly as readily as the others.
     */
    private List<InboundMapEntry> inboundMapEntries(Project p, ModelElementId target) {
        List<InboundMapEntry> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (ownerId.equals(target)) {
                continue;
            }
            ModelElement owner = p.element(ownerId);
            for (var feature : owner.allMaps().entrySet()) {
                for (var entry : feature.getValue().entrySet()) {
                    boolean viaKey = target.equals(entry.getKey());
                    boolean viaValue = entry.getValue() != null && entry.getValue().isReference()
                            && target.equals(entry.getValue().reference());
                    if (viaKey || viaValue) {
                        edges.add(new InboundMapEntry(ownerId, feature.getKey(), entry.getKey(), entry.getValue()));
                    }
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
        if (isSuspended()) {
            // The edit has already been applied by the caller above; suspended means it is not to be recorded.
            droppedWhileSuspended++;
            if (droppedSink != null) {
                droppedSink.accept(op);
            }
            return;
        }
        requireInstalled().record(op);
    }

    /**
     * Stops recording until {@link #resume()}.
     *
     * <p>Sharper here than on the observing backends, and worth saying plainly: this recorder mutates and records
     * in one step, so a suspended edit made through this API <b>changes the model and is not written down</b>.
     * That is what suspension means everywhere — the observing recorders simply make it harder to see, because
     * the mutation arrives from somewhere else. Suspend around an apply, never around editing.
     */
    @Override
    public void suspend() {
        suspendDepth++;
    }

    /** Ends one {@link #suspend()}; recording resumes when the outermost is ended. Never goes below zero. */
    @Override
    public void resume() {
        if (suspendDepth > 0) {
            suspendDepth--;
        }
    }

    @Override
    public boolean isSuspended() {
        return suspendDepth > 0;
    }

    @Override
    public long droppedWhileSuspended() {
        return droppedWhileSuspended;
    }

    @Override
    public void onDropped(java.util.function.Consumer<AbstractOperation> sink) {
        this.droppedSink = sink;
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
        return projectSpace.get();
    }
}
