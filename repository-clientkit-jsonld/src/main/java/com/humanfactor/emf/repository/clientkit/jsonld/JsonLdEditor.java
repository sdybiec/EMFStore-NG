package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The <b>change-capturing JSON-LD editor</b> (ADR 0009) — the high-fidelity counterpart to snapshot-diffing an
 * externally-edited {@code .jsonld} file. Each edit method mutates a live {@code Project} <em>and</em> records the exact
 * Vellum operation for it in one step, so a session of edits yields a precise operation stream — never a coarse
 * whole-document diff. It is the JSON-LD analogue of EMF's {@code NotificationChangeRecorder} and the core
 * {@code ApiChangeRecorder}: the same operations those produce, driven from JSON-LD-shaped edits.
 *
 * <p>ADR 0009's cost note — "the mapper is easy; a change-capturing editor is the real work for high fidelity" — is what
 * this closes. Where a diff must <em>reconstruct</em> operations (and guess at moves/array edits), here every logical
 * edit already knows precisely what changed and emits that operation, so the fine-grained change capture that lets
 * Vellum beat a text VCS is preserved for JSON-LD, not degraded to text-diff quality.
 *
 * <h2>Edit surface</h2>
 * Edits address nodes by JSON-LD {@code @id} (a blank {@code _:label} is skolemized internally, exactly as the mapper
 * does). Predicates are the JSON-LD predicates; the internal {@code @vellum:*} features are rejected.
 * <ul>
 *   <li>{@link #setLiteral} — set/replace/clear a single-valued datatype attribute.</li>
 *   <li>{@link #addLiteral} / {@link #removeLiteral} / {@link #moveLiteral} — add/remove/reorder a value of a
 *       many-valued datatype attribute. JSON arrays are ordered, so a many-valued attribute is ordered
 *       (tracked in the mapper's {@code @vellum:ordered} feature); the first {@code addLiteral} migrates an existing
 *       single scalar into the list so a predicate never lives in both storages at once.</li>
 *   <li>{@link #setReference} — set/replace/clear a single-valued cross-reference.</li>
 *   <li>{@link #addReference} / {@link #removeReference} — add/remove a value of a many-valued cross-reference. JSON-LD
 *       references are unordered sets (the mapper's RDF-set default, adaptation #1), so no ordering bookkeeping is
 *       needed.</li>
 *   <li>{@link #addChild} / {@link #addRoot} — create a contained node (a subtree) under an owner predicate, or under
 *       the document root; encoded through the mapper so containment ownership matches {@code toProject} exactly.</li>
 *   <li>{@link #appendMixedLiteral} / {@link #appendMixedReference} / {@link #removeMixedAt} — build and trim a
 *       <em>mixed</em> predicate that interleaves literals and node values under one predicate, maintaining the
 *       mapper's {@code @vellum:shape:} interleaving string. A predicate becomes mixed only when both kinds are
 *       present; with just one kind these delegate to the plain literal/reference edits.</li>
 *   <li>{@link #remove} — delete a node and its owned containment subtree, detaching it from its owner.</li>
 * </ul>
 * A {@code Tagged} variant of each literal edit ({@link #setTaggedLiteral}, {@link #addTaggedLiteral},
 * {@link #removeTaggedLiteral}, {@link #appendMixedTaggedLiteral}) takes a {@link JsonLdDocument.Literal} carrying a
 * {@code @language} or {@code @type} tag; the tag is encoded into the mapper's self-describing literal envelope, so a
 * tagged value stores and reads back through the ordinary literal path with no extra operation kind.
 *
 * <p>Values within a single many-valued predicate are assumed <b>distinct</b> — the operation model removes by value —
 * matching the rest of the multi-valued surface.
 *
 * <p>Not thread-safe; drive it from one editing thread, as a UI edit loop would. Composite/command grouping is a
 * {@code ProjectSpace} concern layered above, not modeled here.
 */
public final class JsonLdEditor {

    private final JsonLdModelMapping mapper;
    private final Project project;
    private final List<AbstractOperation> recorded = new ArrayList<>();

    /**
     * The project as it was when this editor opened, kept so the recording can be checked against reality.
     *
     * <p>One deep copy per editing session, taken once and never touched again — {@code O(n)} at open, against a
     * recording whose correctness is otherwise unverifiable. See {@link #unrecordedChanges()} for why that trade is
     * worth making here and is not needed on the EMF side.
     */
    private final Project opened;

    public JsonLdEditor(JsonLdModelMapping mapper, Project project) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.project = Objects.requireNonNull(project, "project");
        this.opened = project.copy();
    }

    /** Opens an editor over a fresh project projected from {@code document}. */
    public static JsonLdEditor open(JsonLdModelMapping mapper, JsonLdDocument document) {
        return new JsonLdEditor(mapper, mapper.toProject(document));
    }

    /** Opens an editor over an already-checked-out {@code project} (the realistic flow: check out, edit, commit). */
    public static JsonLdEditor over(JsonLdModelMapping mapper, Project project) {
        return new JsonLdEditor(mapper, project);
    }

    /** The live project being edited (the operations have already been applied to it). */
    public Project project() {
        return project;
    }

    /**
     * The current element for {@code nodeId}, or {@code null} if there is no such node — a read-only accessor a
     * schema-aware wrapper (e.g. a Rubric fail-fast editor) uses to inspect the state an edit would change.
     */
    public ModelElement node(String nodeId) {
        return project.element(JsonLdModelMapping.storedId(nodeId));
    }

    /** The current edited state as a JSON-LD document. */
    public JsonLdDocument document() {
        return mapper.toModel(project);
    }

    /** The operations captured so far, in order — the fine-grained change stream (an immutable snapshot). */
    public List<AbstractOperation> operations() {
        return List.copyOf(recorded);
    }

    /** How many operations have been captured. */
    public int operationCount() {
        return recorded.size();
    }

    /**
     * What changed in the project that this editor did not do — empty when nothing bypassed it.
     *
     * <h2>Why an API recorder needs this and a notification recorder does not</h2>
     * Recording at the API is the higher-fidelity half of the trade: a move is recorded as a move because the method
     * that made it knew it was a move, where a notification recorder has to infer one from a remove and an add. The
     * other half is that a {@code Project} notifies nobody. An EMF model tells {@code NotificationChangeRecorder}
     * about an edit made by code it has never heard of; nothing tells this editor. So an edit that goes around it is
     * not merely unguarded — it is invisible, and the change package would still come back well-formed and wrong.
     *
     * <p>The check is a replay, not a heuristic: apply what was recorded to the project as it was at open, and diff
     * that against the project as it is. An empty result means the recording accounts for every difference. It costs
     * one copy plus one diff, both {@code O(n)}, once per call.
     *
     * <p><b>What bounds it.</b> {@link JsonLdSnapshotDiffer} compares the feature kinds the JSON-LD mapper produces —
     * attributes, many-valued attributes, references. That is total coverage for a project this mapper built, and it
     * would not be for a project carrying EMF-only map or feature-map features. This editor only ever edits the
     * former, so within its own domain the check is exact.
     */
    public List<AbstractOperation> unrecordedChanges() {
        Project replayed = opened.copy();
        for (AbstractOperation operation : recorded) {
            operation.apply(replayed);
        }
        return JsonLdSnapshotDiffer.diff(replayed, project);
    }

    /**
     * Packages the captured operations into a {@link ChangePackage} ready to commit (a snapshot; the editor is
     * unchanged), <b>refusing</b> when the project was changed outside this editor.
     *
     * <p>Refusing is the point. A package that does not account for every change is not a coarser record of the
     * session, it is a wrong one: committing it publishes a version that does not match the model the author is
     * looking at, and replaying it elsewhere reproduces what the editor believed rather than what is there. That is
     * the failure this codebase declines to make quietly, here as on the command-stack side.
     *
     * @throws UnrecordedChangeException when something bypassed the editor; the exception carries what it found
     */
    public ChangePackage changePackage(LogMessage logMessage) {
        List<AbstractOperation> unrecorded = unrecordedChanges();
        if (!unrecorded.isEmpty()) {
            throw new UnrecordedChangeException(unrecorded);
        }
        return new ChangePackage(recorded, logMessage);
    }

    /**
     * As {@link #changePackage}, but folds in a reconstruction of whatever bypassed the editor instead of refusing.
     *
     * <p>The escape hatch for a caller that cannot route every edit through the editor — an importer, a bulk repair,
     * a legacy path — and would rather commit a complete package than none. It is deliberately a second method
     * rather than a flag on the first, because the two produce packages of different quality and the choice should
     * be visible at the call site.
     *
     * <p>The recorded operations keep their fidelity; only the bypassing edits are reconstructed, by
     * {@link JsonLdSnapshotDiffer}, with that differ's documented coarseness — a changed many-valued feature arrives
     * as remove-all-then-add-all, a retyped node as delete-then-create. Applying the result to the project as it was
     * at open reproduces the project as it is now, exactly; it is simply a longer way of saying it.
     */
    public ChangePackage reconciledChangePackage(LogMessage logMessage) {
        List<AbstractOperation> complete = new ArrayList<>(recorded);
        complete.addAll(unrecordedChanges());
        return new ChangePackage(complete, logMessage);
    }

    // --- edits ---------------------------------------------------------------------------------------------------

    /**
     * Sets (or clears, with {@code null}) a single-valued datatype attribute, recording the previous value. If the
     * predicate is currently many-valued, its list is cleared first, so a single set replaces the whole attribute.
     */
    public void setLiteral(String nodeId, String predicate, Object value) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        clearManyValued(element, predicate); // a single set replaces any many-valued representation (no dual storage)
        Object old = element.getAttribute(predicate);
        element.setAttribute(predicate, value);
        recorded.add(new AttributeOperation(element.id(), predicate, old, value));
    }

    /** Adds a value to a many-valued (ordered) datatype attribute, migrating an existing single scalar into the list. */
    public void addLiteral(String nodeId, String predicate, Object value) {
        requireDataPredicate(predicate);
        Objects.requireNonNull(value, "value");
        ModelElement element = require(nodeId);
        migrateScalarToList(element, predicate); // so the predicate lives in one storage, not both
        List<Object> values = element.attributeValues(predicate);
        int index = values.size();
        values.add(value);
        recorded.add(new MultiAttributeOperation(element.id(), predicate, true, index, List.of(value)));
        addOrdered(element, predicate); // JSON arrays are ordered
    }

    /** Removes a value from a many-valued attribute (or clears a single scalar of that value); a no-op if absent. */
    public void removeLiteral(String nodeId, String predicate, Object value) {
        requireDataPredicate(predicate);
        Objects.requireNonNull(value, "value");
        ModelElement element = require(nodeId);
        List<Object> values = element.attributeValues(predicate);
        int index = values.indexOf(value);
        if (index >= 0) {
            values.remove(index);
            recorded.add(new MultiAttributeOperation(element.id(), predicate, false, index, List.of(value)));
            return;
        }
        if (Objects.equals(element.getAttribute(predicate), value)) { // fall back to a single scalar of the same value
            element.setAttribute(predicate, null);
            recorded.add(new AttributeOperation(element.id(), predicate, value, null));
        }
    }

    /** Moves a value within a many-valued (ordered) attribute, recording the move; a no-op if the value is absent. */
    public void moveLiteral(String nodeId, String predicate, Object value, int newIndex) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        List<Object> values = element.attributeValues(predicate);
        int oldIndex = values.indexOf(value);
        if (oldIndex < 0) {
            return;
        }
        values.remove(oldIndex);
        int i = Math.min(Math.max(newIndex, 0), values.size());
        values.add(i, value);
        recorded.add(new MAttributeMoveOperation(element.id(), predicate, value, oldIndex, i));
    }

    /**
     * Sets a single-valued attribute to a tagged literal (a {@code @language}- or {@code @type}-tagged
     * {@link JsonLdDocument.Literal}); an untagged literal behaves exactly like {@link #setLiteral}.
     */
    public void setTaggedLiteral(String nodeId, String predicate, JsonLdDocument.Literal literal) {
        setLiteral(nodeId, predicate, JsonLdModelMapping.encodeLiteral(literal));
    }

    /** Adds a tagged literal to a many-valued (ordered) attribute; see {@link #addLiteral}. */
    public void addTaggedLiteral(String nodeId, String predicate, JsonLdDocument.Literal literal) {
        addLiteral(nodeId, predicate, JsonLdModelMapping.encodeLiteral(literal));
    }

    /** Removes a tagged literal from a many-valued attribute (or clears a scalar of that value); see {@link #removeLiteral}. */
    public void removeTaggedLiteral(String nodeId, String predicate, JsonLdDocument.Literal literal) {
        removeLiteral(nodeId, predicate, JsonLdModelMapping.encodeLiteral(literal));
    }

    /**
     * Appends a literal to a mixed predicate (one that interleaves literals and node values). If the predicate has no
     * node values yet, this is just a many-valued attribute append ({@link #addLiteral}); otherwise the literal joins
     * the list, the {@code @vellum:shape:} string gains an {@code L}, and the predicate is ordered.
     */
    public void appendMixedLiteral(String nodeId, String predicate, Object value) {
        requireDataPredicate(predicate);
        Objects.requireNonNull(value, "value");
        ModelElement element = require(nodeId);
        if (element.references(predicate).isEmpty()) {
            addLiteral(nodeId, predicate, value); // no node values -> a plain many-valued attribute
            return;
        }
        migrateScalarToList(element, predicate); // a mixed predicate keeps its literals in the list
        appendShapeChar(element, predicate, 'L'); // record the shape from the pre-append counts, then append
        List<Object> values = element.attributeValues(predicate);
        recorded.add(new MultiAttributeOperation(element.id(), predicate, true, values.size(), List.of(value)));
        values.add(value);
        addOrdered(element, predicate);
    }

    /** Appends a tagged literal to a mixed predicate; the tag rides in the literal envelope. See {@link #appendMixedLiteral}. */
    public void appendMixedTaggedLiteral(String nodeId, String predicate, JsonLdDocument.Literal literal) {
        appendMixedLiteral(nodeId, predicate, JsonLdModelMapping.encodeLiteral(literal));
    }

    /**
     * Appends a node cross-reference to a mixed predicate. If the predicate has no literals yet, this is just a plain
     * (unordered) reference add ({@link #addReference}); otherwise the reference joins the list, the
     * {@code @vellum:shape:} string gains an {@code N}, and the predicate is ordered.
     */
    public void appendMixedReference(String nodeId, String predicate, String targetId) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        if (!hasLiterals(element, predicate)) {
            addReference(nodeId, predicate, targetId); // no literals -> a plain reference set
            return;
        }
        migrateScalarToList(element, predicate);
        appendShapeChar(element, predicate, 'N');
        ModelElementId target = JsonLdModelMapping.storedId(targetId);
        List<ModelElementId> refs = element.references(predicate);
        // Mixed/ordered content is a non-unique reference: the same target may appear at more than one interleaved
        // position, so this add is stamped unique=false (the merge must not trim a repeated target as it does for a
        // plain unique reference set).
        recorded.add(new MultiReferenceOperation(element.id(), predicate, false, null, true, refs.size(),
                List.of(target), false));
        refs.add(target);
        addOrdered(element, predicate);
    }

    /**
     * Removes the value at interleaved {@code position} from a mixed predicate, updating the {@code @vellum:shape:}
     * string. A no-op when the predicate is not mixed or {@code position} is out of range.
     */
    public void removeMixedAt(String nodeId, String predicate, int position) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        String shapeAttr = JsonLdModelMapping.shapeKey(predicate);
        if (!(element.getAttribute(shapeAttr) instanceof String shape)
                || position < 0 || position >= shape.length()) {
            return;
        }
        char kind = shape.charAt(position);
        int subIndex = 0;
        for (int i = 0; i < position; i++) {
            if (shape.charAt(i) == kind) {
                subIndex++;
            }
        }
        if (kind == 'L') {
            Object value = element.attributeValues(predicate).get(subIndex);
            element.attributeValues(predicate).remove(value); // by value: values are distinct within a predicate
            recorded.add(new MultiAttributeOperation(element.id(), predicate, false, subIndex, List.of(value)));
        } else {
            ModelElementId value = element.references(predicate).get(subIndex);
            element.references(predicate).remove(value);
            recorded.add(new MultiReferenceOperation(element.id(), predicate, false, null, false, subIndex,
                    List.of(value), false)); // non-unique mixed reference
        }
        String updated = shape.substring(0, position) + shape.substring(position + 1);
        Object newShape = updated.isEmpty() ? null : updated; // clear the shape when the predicate empties
        element.setAttribute(shapeAttr, newShape);
        recorded.add(new AttributeOperation(element.id(), shapeAttr, shape, newShape));
    }

    /** Sets (or clears, with {@code null}) a single-valued cross-reference, recording the previous target. */
    public void setReference(String nodeId, String predicate, String targetId) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        List<ModelElementId> ref = element.references(predicate);
        ModelElementId old = ref.isEmpty() ? null : ref.get(0);
        ModelElementId target = targetId == null ? null : JsonLdModelMapping.storedId(targetId);
        ref.clear();
        if (target != null) {
            ref.add(target);
        }
        recorded.add(new SingleReferenceOperation(element.id(), predicate, old, target));
    }

    /**
     * Adds a value to a many-valued cross-reference (an unordered set), recording the add. References are unique — a
     * target already present is skipped (adding it is a no-op, recorded as nothing), so the set never holds
     * duplicates, matching the neutral model's reference semantics (and EMF's {@code EReference} uniqueness).
     */
    public void addReference(String nodeId, String predicate, String targetId) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        ModelElementId target = JsonLdModelMapping.storedId(targetId);
        List<ModelElementId> ref = element.references(predicate);
        if (ref.contains(target)) {
            return; // already a member of the set — a no-op on a unique reference
        }
        int index = ref.size();
        ref.add(target);
        recorded.add(new MultiReferenceOperation(element.id(), predicate, true, index, List.of(target)));
    }

    /** Removes a value from a many-valued cross-reference, recording the remove at its index; a no-op if absent. */
    public void removeReference(String nodeId, String predicate, String targetId) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        ModelElementId target = JsonLdModelMapping.storedId(targetId);
        List<ModelElementId> ref = element.references(predicate);
        int index = ref.indexOf(target);
        if (index < 0) {
            return;
        }
        ref.remove(index);
        recorded.add(new MultiReferenceOperation(element.id(), predicate, false, index, List.of(target)));
    }

    /** Creates {@code child} (and any embedded descendants) as a contained node under {@code ownerId}'s predicate. */
    public String addChild(String ownerId, String predicate, JsonLdDocument.Node child) {
        requireDataPredicate(predicate);
        return embed(require(ownerId), predicate, child);
    }

    /** Creates {@code node} (and any embedded descendants) as a new top-level node under the document root. */
    public String addRoot(JsonLdDocument.Node node) {
        ModelElement root = project.element(JsonLdModelMapping.DOCUMENT_ROOT);
        if (root == null) {
            throw new IllegalStateException("not a JSON-LD-mapped project: missing document root");
        }
        return embed(root, JsonLdModelMapping.CONTAINS, node);
    }

    /**
     * Moves a node — with everything it owns — out of its current container and into {@code newOwnerId}'s
     * {@code newPredicate}, appended at the end.
     *
     * <h2>Why this is one composite and not three edits</h2>
     * The move itself is a {@link ReparentOperation}, so two authors moving one node to two different owners pair
     * on the child and get <b>one graded decision</b> instead of two adds on two different owners that the detector
     * cannot see are about the same thing.
     *
     * <p>But Rubric records containment as a <b>back-pointer on the child</b> — {@code @vellum:owner} and
     * {@code @vellum:ownerFeature} — because a generic JSON-LD document has no schema to answer "is this feature
     * containment?" by name. So moving the edge without rewriting the back-pointer leaves the child claiming an
     * owner that no longer holds it, and every reader of that claim — {@link #collectOwnedSubtree}, the delete
     * cascade, {@code RubricContainmentPolicy} — goes on believing the old parent. The rewrite is therefore not
     * bookkeeping that follows the move; it is <em>half of what the move is</em>, and the two halves are recorded
     * as one {@link CompositeOperation} so a merge can never keep one without the other.
     *
     * <p>That also keeps it to one decision. {@code FineGrainedConflictStrategy} grades a composite by flattening
     * it and taking the worst sub-conflict, so the reparent pair and the {@code @vellum:owner} pair are two edges
     * between the same two top-level operations — one connected component, one question for the author. Recording
     * three loose operations would have asked twice about a single disagreement.
     *
     * <p>A no-op when the node is already there. Nothing else about it moves: an author dragging a section keeps
     * its cross-references, its id, and its whole owned subtree, which follows because containment is a property
     * of the edge and the edge is what moves.
     *
     * @throws IllegalArgumentException when either node is absent or reserved, or when {@code newOwnerId} is the
     *                                  node itself or sits inside the subtree it owns — a move that would make a
     *                                  containment cycle, which is refused here rather than reported afterwards
     * @throws IllegalStateException    when the node has no recorded owner, or when either end is a shape this
     *                                  operation cannot describe: see the two guards in {@link #movableOwner}
     */
    public void move(String nodeId, String newOwnerId, String newPredicate) {
        requireDataPredicate(newPredicate);
        ModelElement child = require(nodeId);
        ModelElement newOwner = require(newOwnerId);
        Owner owner = movableOwner(child, nodeId);

        if (owner.id().equals(newOwner.id()) && owner.feature().equals(newPredicate)) {
            return; // already there
        }
        if (hasLiterals(newOwner, newPredicate)) {
            throw new IllegalStateException("cannot move into the mixed predicate '" + newPredicate + "' on "
                    + newOwnerId + ": its interleaving is carried by a @vellum:shape: string that a reparent does "
                    + "not update — use appendMixedReference");
        }
        List<ModelElement> subtree = new ArrayList<>();
        collectOwnedSubtree(child.id(), subtree);
        for (ModelElement owned : subtree) {
            if (owned.id().equals(newOwner.id())) {
                throw new IllegalArgumentException("cannot move " + nodeId + " into " + newOwnerId
                        + ": that would put the node inside its own containment subtree");
            }
        }

        ModelElement oldOwner = project.element(owner.id());
        List<ModelElementId> from = oldOwner.references(owner.feature());
        int oldIndex = from.indexOf(child.id());
        from.remove(oldIndex);
        List<ModelElementId> to = newOwner.references(newPredicate);
        int newIndex = to.size();
        to.add(child.id());

        List<AbstractOperation> move = new ArrayList<>(3);
        move.add(new ReparentOperation(child.id(), owner.id(), owner.feature(), oldIndex,
                newOwner.id(), newPredicate, newIndex));
        move.add(rewrite(child, JsonLdModelMapping.RK_OWNER, newOwner.id().value()));
        move.add(rewrite(child, JsonLdModelMapping.RK_OWNER_FEATURE, newPredicate));
        recorded.add(new CompositeOperation(move));
    }

    /** The owner a node records, refusing the shapes {@link ReparentOperation} cannot describe. */
    private Owner movableOwner(ModelElement child, String nodeId) {
        if (!(child.getAttribute(JsonLdModelMapping.RK_OWNER) instanceof String ownerValue)
                || !(child.getAttribute(JsonLdModelMapping.RK_OWNER_FEATURE) instanceof String ownerFeature)) {
            throw new IllegalStateException("cannot move " + nodeId + ": it records no owner, so there is no "
                    + "container to move it out of. A node with no owner is a root, and roots are legal");
        }
        ModelElement owner = project.element(ModelElementId.fromString(ownerValue));
        if (owner == null) {
            throw new IllegalStateException("cannot move " + nodeId + ": its recorded owner " + ownerValue
                    + " is not in the project");
        }
        if (!owner.references(ownerFeature).contains(child.id())) {
            // The other structure an owner can hold a child in. A ReparentOperation moves a reference-list edge,
            // so a feature-map entry — which carries its own position among interleaved content — is out of its
            // reach. Refused rather than half-done: detaching the entry and adding a plain reference would lose
            // the interleaving and report success.
            throw new IllegalStateException("cannot move " + nodeId + ": its owner holds it in the feature map '"
                    + ownerFeature + "' rather than in a reference list, and a reparent moves a reference edge");
        }
        if (hasLiterals(owner, ownerFeature)) {
            throw new IllegalStateException("cannot move " + nodeId + " out of the mixed predicate '" + ownerFeature
                    + "': its interleaving is carried by a @vellum:shape: string that a reparent does not update "
                    + "— use removeMixedAt");
        }
        return new Owner(owner.id(), ownerFeature);
    }

    /** Sets a reserved ownership attribute on {@code element} and returns the operation that records it. */
    private static AttributeOperation rewrite(ModelElement element, String feature, String value) {
        Object old = element.getAttribute(feature);
        element.setAttribute(feature, value);
        return new AttributeOperation(element.id(), feature, old, value);
    }

    /** A node's recorded container: which element owns it, and through which feature. */
    private record Owner(ModelElementId id, String feature) {
    }

    /** Deletes a node and its owned containment subtree, detaching it from its owner. A no-op if the node is absent. */
    public void remove(String nodeId) {
        ModelElementId id = JsonLdModelMapping.storedId(nodeId);
        requireData(id, nodeId);
        ModelElement element = project.element(id);
        if (element == null) {
            return;
        }
        detachFromOwner(id, element);
        List<ModelElement> subtree = new ArrayList<>();
        collectOwnedSubtree(id, subtree);
        List<ModelElement> removed = subtree.stream().map(ModelElement::deepCopy).toList();
        for (ModelElement e : subtree) {
            project.removeElement(e.id());
        }
        recorded.add(new CreateDeleteOperation(removed, true)); // embeds the removed state for reversibility
    }

    // --- internals -----------------------------------------------------------------------------------------------

    /** Creates a subtree owned by {@code owner} via {@code feature}, recording the create and the containment edge. */
    private String embed(ModelElement owner, String feature, JsonLdDocument.Node node) {
        List<ModelElement> subtree = mapper.writeSubtree(node, owner.id(), feature);
        for (ModelElement e : subtree) {
            project.addElement(e);
        }
        recorded.add(new CreateDeleteOperation(subtree, false));
        ModelElementId childId = subtree.get(0).id();
        List<ModelElementId> ref = owner.references(feature);
        int index = ref.size();
        ref.add(childId);
        recorded.add(new MultiReferenceOperation(owner.id(), feature, true, index, List.of(childId)));
        return JsonLdModelMapping.jsonId(childId);
    }

    /** Clears any many-valued representation of {@code predicate} (its list and its ordered flag), recording it. */
    private void clearManyValued(ModelElement element, String predicate) {
        List<Object> values = element.attributeValues(predicate);
        if (!values.isEmpty()) {
            List<Object> removed = new ArrayList<>(values);
            values.clear();
            recorded.add(new MultiAttributeOperation(element.id(), predicate, false, 0, removed));
        }
        removeOrdered(element, predicate);
    }

    /** Records {@code predicate} in the mapper's {@code @vellum:ordered} feature (add-only), so it round-trips as a list. */
    private void addOrdered(ModelElement element, String predicate) {
        Object raw = element.getAttribute(JsonLdModelMapping.RK_ORDERED);
        Set<String> ordered = orderedSet(raw);
        if (ordered.add(predicate)) {
            String updated = String.join(" ", ordered);
            element.setAttribute(JsonLdModelMapping.RK_ORDERED, updated);
            recorded.add(new AttributeOperation(element.id(), JsonLdModelMapping.RK_ORDERED, raw, updated));
        }
    }

    /** Drops {@code predicate} from the {@code @vellum:ordered} feature (clearing the feature when it empties). */
    private void removeOrdered(ModelElement element, String predicate) {
        Object raw = element.getAttribute(JsonLdModelMapping.RK_ORDERED);
        Set<String> ordered = orderedSet(raw);
        if (ordered.remove(predicate)) {
            String updated = ordered.isEmpty() ? null : String.join(" ", ordered);
            element.setAttribute(JsonLdModelMapping.RK_ORDERED, updated); // null clears the feature
            recorded.add(new AttributeOperation(element.id(), JsonLdModelMapping.RK_ORDERED, raw, updated));
        }
    }

    private static Set<String> orderedSet(Object raw) {
        Set<String> ordered = new LinkedHashSet<>();
        if (raw instanceof String s && !s.isBlank()) {
            ordered.addAll(Arrays.asList(s.split(" ")));
        }
        return ordered;
    }

    /** Migrates a single scalar attribute into the many-valued list (at index 0), so a predicate lives in one storage. */
    private void migrateScalarToList(ModelElement element, String predicate) {
        Object scalar = element.getAttribute(predicate);
        if (scalar != null) {
            element.setAttribute(predicate, null);
            recorded.add(new AttributeOperation(element.id(), predicate, scalar, null));
            element.attributeValues(predicate).add(0, scalar);
            recorded.add(new MultiAttributeOperation(element.id(), predicate, true, 0, List.of(scalar)));
        }
    }

    private static boolean hasLiterals(ModelElement element, String predicate) {
        return element.getAttribute(predicate) != null || !element.attributeValues(predicate).isEmpty();
    }

    /** Extends the mixed-predicate shape by one {@code L}/{@code N}, from the pre-append counts, recording the change. */
    private void appendShapeChar(ModelElement element, String predicate, char kind) {
        String shapeAttr = JsonLdModelMapping.shapeKey(predicate);
        Object oldShape = element.getAttribute(shapeAttr);
        String base = oldShape instanceof String s ? s : synthesizeShape(element, predicate);
        String updated = base + kind;
        element.setAttribute(shapeAttr, updated);
        recorded.add(new AttributeOperation(element.id(), shapeAttr, oldShape, updated));
    }

    /** The shape a homogeneous predicate implies: its literals ({@code L}) followed by its node values ({@code N}). */
    private static String synthesizeShape(ModelElement element, String predicate) {
        return "L".repeat(element.attributeValues(predicate).size())
                + "N".repeat(element.references(predicate).size());
    }

    /**
     * Removes {@code id} from whatever its recorded owner holds it in, recording the detach.
     *
     * <p>The owner holds it in one of two structures, and which one is not knowable from the back-pointer — it
     * names a feature, not a kind. So both are tried: the reference list first, then the feature map. Leaving the
     * feature-map case out is not a missing tidy-up but a dangling edge: the entry goes on naming an element that
     * the caller is about to remove, and {@code ReferentialIntegrityConstraint} reports it as
     * {@code dangling feature-map entry}.
     */
    private void detachFromOwner(ModelElementId id, ModelElement element) {
        if (!(element.getAttribute(JsonLdModelMapping.RK_OWNER) instanceof String ownerValue)
                || !(element.getAttribute(JsonLdModelMapping.RK_OWNER_FEATURE) instanceof String ownerFeature)) {
            return; // no recorded owner (e.g. a dangling node) — nothing to detach
        }
        ModelElement owner = project.element(ModelElementId.fromString(ownerValue));
        if (owner == null) {
            return;
        }
        List<ModelElementId> ref = owner.references(ownerFeature);
        int index = ref.indexOf(id);
        if (index >= 0) {
            ref.remove(index);
            recorded.add(new MultiReferenceOperation(owner.id(), ownerFeature, false, index, List.of(id)));
            return;
        }
        detachFeatureMapEntry(owner, ownerFeature, id);
    }

    /**
     * Removes the feature-map entry on {@code owner} that holds {@code id}, recording the reversible remove.
     *
     * <p>Highest index first, and only because a {@code FeatureMapOperation} names the index it removed at:
     * clearing a lower one first shifts every entry after it, so the indices recorded in the later operations would
     * describe positions that no longer hold what they say. The same ordering rule the delete scrubs elsewhere use.
     */
    private void detachFeatureMapEntry(ModelElement owner, String feature, ModelElementId id) {
        List<FeatureMapEntry> entries = owner.featureMap(feature);
        for (int i = entries.size() - 1; i >= 0; i--) {
            FeatureMapEntry entry = entries.get(i);
            if (entry.isReference() && entry.value().reference().equals(id)) {
                entries.remove(i);
                recorded.add(new FeatureMapOperation(owner.id(), feature, false, i, entry));
            }
        }
    }

    /**
     * Depth-first over the containment subtree {@code id} owns (via {@code RK_OWNER}/{@code RK_OWNER_FEATURE}).
     *
     * <p>Both structures that can hold an owned child are walked: a plain reference predicate, and a <b>feature-map
     * entry</b>. This read references alone, which was wrong for as long as Rubric has had feature maps — its
     * grammar puts containment in them deliberately, for mixed content
     * ({@code {"bold": {"ref": "Bold", "containment": true}}}), so deleting a paragraph left its bold runs in the
     * project owned by nothing. Nothing reported it: an element with no container is a <em>root</em>, and a root is
     * legal, so the orphans violated no invariant.
     *
     * <p>Keyed maps are the third structure a {@code ModelElement} can hold an id in, and they are deliberately
     * <b>not</b> walked. A Rubric feature is an {@code attr}, a {@code ref} or a {@code featureMap} — there is no
     * map-valued feature in the grammar — and the neutral JSON-LD mapping never writes one either, so a branch for
     * them could not run. Adding it would be a fourth reader of an edge kind nothing here creates, which is the
     * shape this codebase has twice found decaying unnoticed. When Rubric grows a map feature, this is where it goes.
     */
    private void collectOwnedSubtree(ModelElementId id, List<ModelElement> out) {
        ModelElement element = project.element(id);
        if (element == null) {
            return;
        }
        out.add(element);
        for (Map.Entry<String, List<ModelElementId>> reference : element.allReferences().entrySet()) {
            if (JsonLdModelMapping.isReservedFeature(reference.getKey())) {
                continue;
            }
            for (ModelElementId childId : reference.getValue()) {
                if (ownsChild(id, reference.getKey(), childId)) {
                    collectOwnedSubtree(childId, out); // an embedded (owned) child is part of the subtree
                }
            }
        }
        for (Map.Entry<String, List<FeatureMapEntry>> feature : element.allFeatureMaps().entrySet()) {
            if (JsonLdModelMapping.isReservedFeature(feature.getKey())) {
                continue;
            }
            for (FeatureMapEntry entry : feature.getValue()) {
                // A datatype entry holds no edge; a CROSS-reference entry holds one this element does not own, and
                // the ownership test is what tells the two reference cases apart.
                if (entry.isReference() && ownsChild(id, feature.getKey(), entry.value().reference())) {
                    collectOwnedSubtree(entry.value().reference(), out);
                }
            }
        }
    }

    /** True when {@code childId} records {@code owner} as its container via {@code feature}. */
    private boolean ownsChild(ModelElementId owner, String feature, ModelElementId childId) {
        ModelElement child = project.element(childId);
        return child != null
                && owner.value().equals(child.getAttribute(JsonLdModelMapping.RK_OWNER))
                && feature.equals(child.getAttribute(JsonLdModelMapping.RK_OWNER_FEATURE));
    }

    private ModelElement require(String nodeId) {
        ModelElementId id = JsonLdModelMapping.storedId(nodeId);
        requireData(id, nodeId);
        ModelElement element = project.element(id);
        if (element == null) {
            throw new IllegalArgumentException("no such node: " + nodeId);
        }
        return element;
    }

    private static void requireData(ModelElementId id, String nodeId) {
        if (JsonLdModelMapping.isReservedFeature(id.value())) {
            throw new IllegalArgumentException("cannot edit a reserved node: " + nodeId);
        }
    }

    private static void requireDataPredicate(String predicate) {
        Objects.requireNonNull(predicate, "predicate");
        if (JsonLdModelMapping.isReservedFeature(predicate)) {
            throw new IllegalArgumentException("cannot edit a reserved feature: " + predicate);
        }
    }
}
