package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Edges that name an element the project no longer holds, and the operations that remove them.
 *
 * <p>Two callers, one rule — <i>a delete is authoritative over references to what it deleted</i>:
 * <ul>
 *   <li>the <b>merge</b>, after it applies an incoming delete under a local reference (spec §9.3), where this began as
 *       {@code Merger.scrubDanglingReferences};</li>
 *   <li>a <b>commit</b> whose batch deletes something. A live EMF model's plain remove — what EMF's Cut does, so the item
 *       can be pasted back with its references whole — leaves other references pointing at the removed object. The
 *       recorder writes the remove and nothing for those references, and the server, which validates what operations
 *       name rather than the state they leave, accepted the batch: head then held a dangling edge, which a live model
 *       built fresh from disk cannot hold and one updated step by step does, so two replicas of one head differed
 *       (design ledger, 2026-12-09). A commit is where EMF itself insists on resolution — it will not save a resource
 *       with a dangling reference — so that is where the scrub runs. Cutting, committing and only then pasting loses
 *       the references to the pasted item; that was the decision, recorded with it.</li>
 * </ul>
 */
public final class DanglingEdges {

    private DanglingEdges() {
    }

    /** Whether any operation in {@code ops}, at any depth, deletes an element. */
    public static boolean deletesSomething(List<AbstractOperation> ops) {
        for (AbstractOperation op : ops) {
            if (op instanceof CreateDeleteOperation cd && cd.isDelete()) {
                return true;
            }
            if (op instanceof CompositeOperation composite && deletesSomething(composite.subOperations())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Removes every edge that names an element no longer present in {@code workspace}, applying each removal and
     * returning the removal operations so the commit carries the same scrub. Single- and multi-valued references
     * alike are stored as ordered id lists, so one uniform positional remove ({@link MultiReferenceOperation}) cleans
     * both; duplicate dangling values are removed one at a time. Removing an edge never deletes an element, so a
     * single pass over the present elements reaches a fixpoint.
     *
     * <p><b>"Every edge" is four structures, not one.</b> This walked {@code allReferences()} only, so a
     * delete-vs-reference merge left a feature-map entry or a keyed-map entry pointing at the element the merge had
     * just deleted — and reported {@code isMerged() == true} while doing it. The merged workspace was
     * referentially inconsistent and {@code mergedPending} carried no scrub for the edge, so the re-commit did not
     * repair it either. This is the merge-time twin of the same omission in the client's delete scrub and in the
     * integrity constraint that was supposed to catch both.
     */
    public static List<AbstractOperation> scrub(Project workspace) {
        Set<ModelElementId> present = new LinkedHashSet<>();
        for (ModelElementId id : workspace.elementIds()) {
            present.add(id);
        }
        List<AbstractOperation> scrubs = new ArrayList<>();
        for (ModelElementId id : new ArrayList<>(present)) {
            ModelElement element = workspace.element(id);
            for (String feature : new ArrayList<>(element.allReferences().keySet())) {
                int idx;
                while ((idx = firstAbsent(element.references(feature), present)) >= 0) {
                    ModelElementId target = element.references(feature).get(idx);
                    AbstractOperation scrub = new MultiReferenceOperation(id, feature, false, idx, List.of(target));
                    scrub.apply(workspace);
                    scrubs.add(scrub);
                }
            }
            scrubDanglingFeatureMapEntries(workspace, element, id, present, scrubs);
            scrubDanglingMapEntries(workspace, element, id, present, scrubs);
        }
        return scrubs;
    }

    /**
     * Feature-map entries whose value references an absent element. Removed highest index first: a
     * {@link FeatureMapOperation} records the index it removed at, and taking a lower index first would shift every
     * entry after it, invalidating the indices the later operations carry.
     */
    private static void scrubDanglingFeatureMapEntries(Project workspace, ModelElement element, ModelElementId id,
                                                       Set<ModelElementId> present, List<AbstractOperation> scrubs) {
        for (String feature : new ArrayList<>(element.allFeatureMaps().keySet())) {
            List<FeatureMapEntry> entries = element.featureMap(feature);
            for (int i = entries.size() - 1; i >= 0; i--) {
                FeatureMapEntry entry = entries.get(i);
                if (entry.isReference() && !present.contains(entry.value().reference())) {
                    AbstractOperation scrub = new FeatureMapOperation(id, feature, false, i, entry);
                    scrub.apply(workspace);
                    scrubs.add(scrub);
                }
            }
        }
    }

    /**
     * Keyed-map entries whose value <i>or key</i> references an absent element — this model permits
     * {@code ModelElementId} keys, so the key is an edge too, and it is the one that does not look like one.
     */
    private static void scrubDanglingMapEntries(Project workspace, ModelElement element, ModelElementId id,
                                                Set<ModelElementId> present, List<AbstractOperation> scrubs) {
        for (String feature : new ArrayList<>(element.allMaps().keySet())) {
            for (Map.Entry<Object, MapValue> e : new ArrayList<>(element.mapValues(feature).entrySet())) {
                MapValue value = e.getValue();
                boolean danglingKey = e.getKey() instanceof ModelElementId k && !present.contains(k);
                boolean danglingValue = value != null && value.isReference() && !present.contains(value.reference());
                if (danglingKey || danglingValue) {
                    AbstractOperation scrub = new MapOperation(id, feature, e.getKey(), value, null);
                    scrub.apply(workspace);
                    scrubs.add(scrub);
                }
            }
        }
    }

    /** The index of the first value not in {@code present}, or {@code -1} if every value resolves. */
    private static int firstAbsent(List<ModelElementId> refs, Set<ModelElementId> present) {
        for (int i = 0; i < refs.size(); i++) {
            if (!present.contains(refs.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
