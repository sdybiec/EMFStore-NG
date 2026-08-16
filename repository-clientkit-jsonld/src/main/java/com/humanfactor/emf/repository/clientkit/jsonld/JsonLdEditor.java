package com.humanfactor.emf.repository.clientkit.jsonld;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
 *   <li>{@link #setReference} — set/replace/clear a single-valued cross-reference.</li>
 *   <li>{@link #addReference} / {@link #removeReference} — add/remove a value of a many-valued cross-reference. JSON-LD
 *       references are unordered sets (the mapper's RDF-set default, adaptation #1), so no ordering bookkeeping is
 *       needed.</li>
 *   <li>{@link #addChild} / {@link #addRoot} — create a contained node (a subtree) under an owner predicate, or under
 *       the document root; encoded through the mapper so containment ownership matches {@code toProject} exactly.</li>
 *   <li>{@link #remove} — delete a node and its owned containment subtree, detaching it from its owner.</li>
 * </ul>
 * Multi-valued <em>attributes</em>, mixed literal/node predicates, tagged (language/datatype) literals, and reorders
 * are outside this v1 editing surface — such documents still round-trip through {@link JsonLdModelMapping}; the editor
 * simply does not yet emit those specific operations.
 *
 * <p>Not thread-safe; drive it from one editing thread, as a UI edit loop would. Composite/command grouping is a
 * {@code ProjectSpace} concern layered above, not modeled here.
 */
public final class JsonLdEditor {

    private final JsonLdModelMapping mapper;
    private final Project project;
    private final List<AbstractOperation> recorded = new ArrayList<>();

    public JsonLdEditor(JsonLdModelMapping mapper, Project project) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.project = Objects.requireNonNull(project, "project");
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

    /** Packages the captured operations into a {@link ChangePackage} ready to commit (a snapshot; the editor is unchanged). */
    public ChangePackage changePackage(LogMessage logMessage) {
        return new ChangePackage(recorded, logMessage);
    }

    // --- edits ---------------------------------------------------------------------------------------------------

    /** Sets (or clears, with {@code null}) a single-valued datatype attribute, recording the previous value. */
    public void setLiteral(String nodeId, String predicate, Object value) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        Object old = element.getAttribute(predicate);
        element.setAttribute(predicate, value);
        recorded.add(new AttributeOperation(element.id(), predicate, old, value));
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

    /** Adds a value to a many-valued cross-reference (an unordered set), recording the add. */
    public void addReference(String nodeId, String predicate, String targetId) {
        requireDataPredicate(predicate);
        ModelElement element = require(nodeId);
        ModelElementId target = JsonLdModelMapping.storedId(targetId);
        List<ModelElementId> ref = element.references(predicate);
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

    /** Removes {@code id} from its recorded owner's containment list, recording the detach. */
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
        }
    }

    /** Depth-first over the containment subtree {@code id} owns (via {@code RK_OWNER}/{@code RK_OWNER_FEATURE}). */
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
                ModelElement child = project.element(childId);
                if (child != null
                        && id.value().equals(child.getAttribute(JsonLdModelMapping.RK_OWNER))
                        && reference.getKey().equals(child.getAttribute(JsonLdModelMapping.RK_OWNER_FEATURE))) {
                    collectOwnedSubtree(childId, out); // an embedded (owned) child is part of the subtree
                }
            }
        }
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
