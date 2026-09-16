package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.editsession.SessionEditor;
import com.humanfactor.emf.repository.model.ContainmentEdges;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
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
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

    /** Which features own their targets, so a delete knows what it takes with it. */
    private final ContainmentPolicy containment;

    /**
     * A recorder whose model has no declared containment: a delete removes exactly the element named, which is
     * what every caller got before {@link #ApiChangeRecorder(ContainmentPolicy)} existed.
     */
    public ApiChangeRecorder() {
        this(ContainmentPolicy.defaults());
    }

    /** A recorder that cascades a delete down {@code containment} — see {@link #delete}. */
    public ApiChangeRecorder(ContainmentPolicy containment) {
        this.containment = containment;
    }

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
     * Deletes an element <b>and everything it contains</b>, recording the delete (embedding the removed state).
     * Following EMF's {@code EcoreUtil.delete} contract, every reference elsewhere in the model that names any
     * deleted element is scrubbed first, so the delete never strands a dangling reference — the same operation
     * sequence the EMF {@code NotificationChangeRecorder} produces for a delete. When inbound edges exist the
     * whole thing is one reversible {@link CompositeOperation} (scrubs, then the delete); with none, it stays a
     * single delete op.
     *
     * <p><b>The cascade.</b> Which features own their targets comes from the {@link ContainmentPolicy} this
     * recorder was built with. Under {@link ContainmentPolicy#defaults()} nothing is containment, the closure is
     * the named element alone, and this behaves exactly as it did before cascading existed — so a caller that
     * never supplied a policy sees no change at all.
     *
     * <p>Without the cascade, deleting a parent left its children in the project with nothing containing them.
     * That state is not a violation any single-state invariant can report: an element with no container is a
     * <em>root</em>, and roots are legal (see {@code ContainmentAcyclicConstraint}). So the orphan was
     * indistinguishable from a legitimate top-level element, and nothing downstream could tell that a subtree had
     * been beheaded. Cascading at the point of deletion is what prevents it, rather than detecting it later.
     *
     * <p>The whole closure travels in <b>one</b> {@link CreateDeleteOperation}, which is what keeps it
     * reversible and is why the closure is computed on the client rather than expanded by the server.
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
        if (p.element(id) == null) {
            return;
        }
        List<ModelElementId> closure = containmentClosure(p, id);
        Set<ModelElementId> doomed = new LinkedHashSet<>(closure);

        List<InboundReference> inbound = inboundReferences(p, doomed);
        List<InboundFeatureMap> inboundMapEntries = inboundFeatureMaps(p, doomed);
        List<InboundMapEntry> inboundKeyed = inboundMapEntries(p, doomed);
        if (inbound.isEmpty() && inboundMapEntries.isEmpty() && inboundKeyed.isEmpty()) {
            removeAndRecordDelete(p, closure);
            return;
        }
        beginComposite();
        for (InboundReference ref : inbound) {
            // One edge can name several members of the closure — a list holding both a parent and its child —
            // so every doomed id is cleared from it, not just the one that put the edge on the list.
            for (ModelElementId target : closure) {
                while (project().element(ref.owner()).references(ref.feature()).contains(target)) {
                    removeFromReference(ref.owner(), ref.feature(), target); // loop clears duplicates
                }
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
        removeAndRecordDelete(p, closure);
        endComposite();
    }

    /**
     * The element and everything it owns, breadth-first, the requested element first.
     *
     * <p>Head-first is not cosmetic: {@code CreateDeleteOperation.modelElementId()} answers with
     * {@code elements.get(0)}, so the head is what every reader that asks for "the" element of this operation
     * sees, and it should be the subtree root the caller named rather than an arbitrary descendant.
     *
     * <p>The walk is cycle-safe by its visited set. A containment cycle is a violation — it is what
     * {@code ContainmentAcyclicConstraint} reports — but a delete that hangs on invalid state is a worse failure
     * than one that deletes the reachable set and lets the constraint say so.
     *
     * <p>Under {@link ContainmentPolicy#defaults()} nothing is containment, so this is always
     * {@code [id]} and the delete is exactly the single-element delete it was before.
     */
    private List<ModelElementId> containmentClosure(Project p, ModelElementId root) {
        List<ModelElementId> ordered = new ArrayList<>();
        Set<ModelElementId> seen = new LinkedHashSet<>();
        Deque<ModelElementId> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            ModelElementId id = queue.poll();
            if (!seen.add(id)) {
                continue;
            }
            ModelElement element = p.element(id);
            if (element == null) {
                continue; // a containment edge to an element that is not here: nothing of ours to delete
            }
            ordered.add(id);
            for (ContainmentEdges.Edge edge : ContainmentEdges.outgoing(element, containment)) {
                queue.add(edge.child());
            }
        }
        return ordered;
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

    /**
     * Removes the whole closure and records it as <b>one</b> delete carrying every element's state, so the
     * operation stays reversible: {@code reverse()} re-creates the subtree, which it can only do if the subtree
     * travelled inside the operation. That is also why the closure is computed here and not on the server — a
     * server-side expansion would produce an operation that cannot rebuild what it removed.
     */
    private void removeAndRecordDelete(Project p, List<ModelElementId> closure) {
        List<ModelElement> embedded = new ArrayList<>();
        for (ModelElementId id : closure) {
            ModelElement element = p.element(id);
            if (element != null) {
                embedded.add(element.deepCopy()); // every copy taken before any removal
            }
        }
        for (ModelElementId id : closure) {
            p.removeElement(id);
        }
        record(new CreateDeleteOperation(embedded, true));
    }

    /** Whether {@code values} names any doomed element — the closure form of a plain {@code contains}. */
    private static boolean namesAny(List<ModelElementId> values, Set<ModelElementId> targets) {
        for (ModelElementId value : values) {
            if (targets.contains(value)) {
                return true;
            }
        }
        return false;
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
    private List<InboundReference> inboundReferences(Project p, Set<ModelElementId> targets) {
        List<InboundReference> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (targets.contains(ownerId)) {
                continue; // an owner inside the closure goes away with it, edges and all
            }
            ModelElement owner = p.element(ownerId);
            for (var entry : owner.allReferences().entrySet()) {
                if (namesAny(entry.getValue(), targets)) {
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
    private List<InboundFeatureMap> inboundFeatureMaps(Project p, Set<ModelElementId> targets) {
        List<InboundFeatureMap> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (targets.contains(ownerId)) {
                continue;
            }
            ModelElement owner = p.element(ownerId);
            for (var feature : owner.allFeatureMaps().entrySet()) {
                List<FeatureMapEntry> entries = feature.getValue();
                for (int i = entries.size() - 1; i >= 0; i--) {
                    FeatureMapEntry entry = entries.get(i);
                    if (entry.isReference() && targets.contains(entry.value().reference())) {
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
    private List<InboundMapEntry> inboundMapEntries(Project p, Set<ModelElementId> targets) {
        List<InboundMapEntry> edges = new ArrayList<>();
        for (ModelElementId ownerId : p.elementIds()) {
            if (targets.contains(ownerId)) {
                continue;
            }
            ModelElement owner = p.element(ownerId);
            for (var feature : owner.allMaps().entrySet()) {
                for (var entry : feature.getValue().entrySet()) {
                    boolean viaKey = targets.contains(entry.getKey());
                    boolean viaValue = entry.getValue() != null && entry.getValue().isReference()
                            && targets.contains(entry.getValue().reference());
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

    /**
     * Moves {@code child} out of {@code oldParent.oldFeature} and into {@code newParent.newFeature}, recorded as
     * <b>one</b> {@link ReparentOperation} rather than a remove plus an add.
     *
     * <p>The shape is the point. Written as two operations the move has no shared key — the remove names one owner,
     * the add names another — so two actors moving one child to two different parents produce four operations the
     * conflict detector cannot pair, and set-union leaves the child in both parents. One operation keyed on the
     * child pairs on the rule the detector already has. {@link ReparentOperation} carries the reasoning.
     *
     * <p>A no-op, recorded as nothing, when the child is not in the old feature — the same tolerance
     * {@link #removeFromReference} and {@link #moveReference} have for being told about a value that is not there.
     *
     * <p>The recorded {@code newIndex} is the <b>clamped</b> one, taken after the detach, so replaying the
     * operation reproduces this mutation exactly rather than approximately; {@link ReparentOperation#apply} clamps
     * the same way. Within a single feature the two ends coincide and the effect is a move — legal, and the index
     * arithmetic is the one {@link #moveReference} already does — but prefer {@code moveReference} there, since a
     * reorder is not a containment change and does not need the pairing key this operation buys.
     *
     * <p>This does not check that either feature <em>is</em> containment: this recorder is metamodel-agnostic and
     * {@link #containment} answers by feature name only for the delete cascade. A caller that reparents across a
     * non-containment feature gets a well-formed operation describing exactly what it asked for.
     */
    public void reparent(ModelElementId child, ModelElementId oldParent, String oldFeature,
                         ModelElementId newParent, String newFeature, int newIndex) {
        ModelElement from = require(oldParent);
        ModelElement to = require(newParent);
        List<ModelElementId> source = from.references(oldFeature);
        int oldIndex = source.indexOf(child);
        if (oldIndex < 0) {
            return; // not where the caller says it is — move nothing, record nothing
        }
        source.remove(oldIndex);
        List<ModelElementId> target = to.references(newFeature);
        if (target.contains(child)) {
            // Already in the destination, so the detach above is the whole mutation — references are unique, and
            // inserting beside itself would put the same element twice in a containment feature. Still recorded,
            // because the detach is a real change and ReparentOperation.apply reproduces exactly this.
            record(new ReparentOperation(child, oldParent, oldFeature, oldIndex, newParent, newFeature,
                    target.indexOf(child)));
            return;
        }
        int i = Math.min(Math.max(newIndex, 0), target.size());
        target.add(i, child);
        record(new ReparentOperation(child, oldParent, oldFeature, oldIndex, newParent, newFeature, i));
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
