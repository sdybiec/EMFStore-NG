package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * A seeded workload generator across the <b>full</b> operation catalog (design note §"Option 2", coverage table) —
 * the increment past attribute-only editing. It drives one actor's {@link ApiChangeRecorder} for the kinds the
 * neutral recorder exposes (attribute, single/multi reference + move, create/delete, composite) and constructs the
 * remaining kinds directly (multi-attribute + move, map, feature-map + move), applying them to the local model and
 * recording them onto the same {@link ProjectSpace} — the exact apply-then-record contract the recorder itself uses.
 *
 * <p>Features are plain strings on the metamodel-agnostic neutral model, drawn from deliberately <b>small</b> pools so
 * concurrent actors collide on the same {@code (element, feature)} and the merge engine's index tables, keyed slots,
 * and ordering rules are genuinely exercised. Every emission is a pure function of the per-step seed, and a per-kind
 * {@link #counts() histogram} lets a test assert the whole catalog was hit.
 *
 * <p><b>Referential integrity is kept valid on purpose.</b> The server validates each committed change package and
 * rejects a package that references or deletes an element it does not know (use-before-create, delete-of-unknown). To
 * stay within what a well-behaved client would ever commit, this generator edits and references only the <b>stable
 * seed elements</b> (which no actor deletes), and deletes only elements <b>it itself created</b>. Adversarial
 * cross-element integrity (delete-vs-reference, concurrent double-delete) is a deliberate later increment — it needs
 * the merge step to reconcile dangling references before the re-commit, not just a rebase.
 *
 * <p><b>Multi-valued features are modelled as unique-valued.</b> Multi-reference <em>targets</em> come from a
 * <b>disjoint per-actor slice</b> of the seed (and an actor never re-adds a value already present), and multi-valued
 * datatype adds (multi-attribute, feature-map) use <b>globally-unique values</b> tagged by actor. So two actors never
 * add the same {@code (element, feature, value)}, which would leave a duplicate entry. (The harness surfaced that
 * concurrent same-value adds to a value-keyed multi-valued feature — reference <em>or</em> attribute — do <em>not</em>
 * converge under the current merge; whether Vellum should converge a would-be-duplicate is a flagged follow-up tracked
 * against this note, not something this Tier-A skeleton asserts.)
 */
final class EditGenerator {

    /** The catalog coverage buckets — one per operation class/variant the generator can emit. */
    enum OpKind {
        ATTRIBUTE, SINGLE_REF, MULTI_REF_ADD, MULTI_REF_REMOVE, MULTI_REF_MOVE,
        MULTI_ATTR_ADD, MULTI_ATTR_REMOVE, MULTI_ATTR_MOVE, MAP,
        FEATUREMAP_ADD, FEATUREMAP_REMOVE, FEATUREMAP_MOVE, CREATE, DELETE, COMPOSITE
    }

    private static final String[] ATTRS = {"title", "category", "pages", "note"};
    private static final String[] SINGLE_REFS = {"author", "editor"};
    private static final String[] MULTI_REFS = {"tags", "related"};
    private static final String MULTI_ATTR = "keywords";
    private static final String MAP = "props";
    private static final String FEATURE_MAP = "content";
    private static final String[] FM_MEMBERS = {"text", "note"};
    private static final int MAX_CREATED = 24;

    private final ProjectSpace space;
    private final ApiChangeRecorder recorder;
    private final String tag;
    private final List<ModelElementId> seedIds;       // the stable population: edited and referenced, never deleted
    private final List<ModelElementId> refTargets;    // this actor's disjoint slice of the seed, its multi-ref targets
    private final List<ModelElementId> ownCreated = new ArrayList<>(); // this actor's creations, the only delete targets
    private final EnumMap<OpKind, Integer> counts = new EnumMap<>(OpKind.class);

    private int createdCounter;
    private int valueSeq; // makes multi-valued datatype adds globally unique (tagged), so no duplicate entries arise

    /**
     * @param actorIndex this actor's index in {@code [0, actorCount)}
     * @param actorCount total actors — used to partition multi-reference targets into disjoint per-actor slices
     */
    EditGenerator(ProjectSpace space, ApiChangeRecorder recorder, String tag, int actorIndex, int actorCount) {
        this.space = space;
        this.recorder = recorder;
        this.tag = tag;
        this.seedIds = new ArrayList<>();
        for (ModelElementId id : space.project().elementIds()) {
            seedIds.add(id); // snapshotted at checkout: the model before any edit — never deleted by the harness
        }
        this.refTargets = new ArrayList<>();
        for (int i = actorIndex; i < seedIds.size(); i += actorCount) {
            refTargets.add(seedIds.get(i)); // a disjoint slice, so two actors never add the same multi-ref value
        }
        if (refTargets.isEmpty()) {
            refTargets.addAll(seedIds); // degenerate case (more actors than seed elements)
        }
    }

    /** Emits {@code count} operations, deterministically from {@code seed}. */
    void emit(int count, long seed) {
        Random rnd = new Random(seed);
        for (int i = 0; i < count; i++) {
            op(rnd, true);
        }
    }

    Map<OpKind, Integer> counts() {
        return counts;
    }

    /** Dispatches one weighted operation. {@code allowComposite} is false inside a composite (no nesting here). */
    private void op(Random rnd, boolean allowComposite) {
        int roll = rnd.nextInt(allowComposite ? 100 : 94); // exclude the composite band when already inside one
        if (roll < 28) {
            attribute(rnd);
        } else if (roll < 38) {
            singleRef(rnd);
        } else if (roll < 52) {
            multiRef(rnd);
        } else if (roll < 66) {
            multiAttribute(rnd);
        } else if (roll < 74) {
            map(rnd);
        } else if (roll < 88) {
            featureMap(rnd);
        } else if (roll < 94) {
            createOrDelete(rnd);
        } else {
            composite(rnd);
        }
    }

    // ---- recorder-backed kinds -------------------------------------------------------------------------------

    private void attribute(Random rnd) {
        recorder.setAttribute(seed(rnd), pick(ATTRS, rnd), "v-" + rnd.nextInt(1000));
        tick(OpKind.ATTRIBUTE);
    }

    private void singleRef(Random rnd) {
        recorder.setSingleReference(seed(rnd), pick(SINGLE_REFS, rnd), seed(rnd));
        tick(OpKind.SINGLE_REF);
    }

    private void multiRef(Random rnd) {
        ModelElementId id = seed(rnd);
        String feature = pick(MULTI_REFS, rnd);
        List<ModelElementId> ref = space.project().element(id).references(feature);
        int size = ref.size();
        ModelElementId addTarget = (size == 0 || rnd.nextInt(3) == 0) ? uniqueTarget(ref, rnd) : null;
        if (addTarget != null) {
            recorder.addToReference(id, feature, rnd.nextInt(size + 1), List.of(addTarget));
            tick(OpKind.MULTI_REF_ADD);
        } else if (size >= 2 && rnd.nextBoolean()) {
            recorder.moveReference(id, feature, ref.get(rnd.nextInt(size)), rnd.nextInt(size));
            tick(OpKind.MULTI_REF_MOVE);
        } else if (size >= 1) {
            recorder.removeFromReference(id, feature, ref.get(rnd.nextInt(size)));
            tick(OpKind.MULTI_REF_REMOVE);
        }
        // else: empty list and no fresh target this draw — skip (rare); a later step will add.
    }

    /** A target from this actor's disjoint slice that is not already in {@code ref} (keeps the reference a set). */
    private ModelElementId uniqueTarget(List<ModelElementId> ref, Random rnd) {
        for (int attempt = 0; attempt < 6; attempt++) {
            ModelElementId candidate = refTargets.get(rnd.nextInt(refTargets.size()));
            if (!ref.contains(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private void createOrDelete(Random rnd) {
        boolean create = ownCreated.isEmpty() || (createdCounter < MAX_CREATED && rnd.nextBoolean());
        if (create) {
            ModelElementId id = ModelElementId.fromString("gen-" + tag + "-" + createdCounter++);
            ModelElement element = ModelElement.create(id, "Gen");
            element.setAttribute("title", "created-" + tag);
            recorder.create(element);
            ownCreated.add(id);
            tick(OpKind.CREATE);
        } else {
            recorder.delete(ownCreated.remove(rnd.nextInt(ownCreated.size()))); // only ever delete our own creations
            tick(OpKind.DELETE);
        }
    }

    private void composite(Random rnd) {
        space.beginComposite();
        int n = 2 + rnd.nextInt(3);
        for (int i = 0; i < n; i++) {
            op(rnd, false);
        }
        space.endComposite();
        tick(OpKind.COMPOSITE);
    }

    // ---- directly-constructed kinds (not on the recorder API): apply to the model, then record ---------------

    private void multiAttribute(Random rnd) {
        ModelElementId id = seed(rnd);
        List<Object> values = space.project().element(id).attributeValues(MULTI_ATTR);
        int size = values.size();
        int choice = rnd.nextInt(3);
        if (size == 0 || choice == 0) {
            applyAndRecord(new MultiAttributeOperation(id, MULTI_ATTR, true, size, List.of(uniqueValue("kw"))));
            tick(OpKind.MULTI_ATTR_ADD);
        } else if (choice == 1 || size < 2) {
            int idx = rnd.nextInt(size);
            applyAndRecord(new MultiAttributeOperation(id, MULTI_ATTR, false, idx, List.of(values.get(idx))));
            tick(OpKind.MULTI_ATTR_REMOVE);
        } else {
            int from = rnd.nextInt(size);
            int to = (from + 1 + rnd.nextInt(size - 1)) % size; // a real reordering; safe because size >= 2 here
            applyAndRecord(new MAttributeMoveOperation(id, MULTI_ATTR, values.get(from), from, to));
            tick(OpKind.MULTI_ATTR_MOVE);
        }
    }

    private void map(Random rnd) {
        ModelElementId id = seed(rnd);
        Object key = "k-" + rnd.nextInt(8); // small key space so concurrent puts overwrite the same slot
        MapValue oldValue = space.project().element(id).mapValues(MAP).get(key);
        applyAndRecord(new MapOperation(id, MAP, key, oldValue, MapValue.datatype("mv-" + rnd.nextInt(1000))));
        tick(OpKind.MAP);
    }

    private void featureMap(Random rnd) {
        ModelElementId id = seed(rnd);
        List<FeatureMapEntry> entries = space.project().element(id).featureMap(FEATURE_MAP);
        int size = entries.size();
        int choice = rnd.nextInt(3);
        if (size == 0 || choice == 0) {
            FeatureMapEntry entry = FeatureMapEntry.datatype(pick(FM_MEMBERS, rnd), uniqueValue("fm"));
            applyAndRecord(new FeatureMapOperation(id, FEATURE_MAP, true, size, entry));
            tick(OpKind.FEATUREMAP_ADD);
        } else if (choice == 1 || size < 2) {
            int idx = rnd.nextInt(size);
            applyAndRecord(new FeatureMapOperation(id, FEATURE_MAP, false, idx, entries.get(idx)));
            tick(OpKind.FEATUREMAP_REMOVE);
        } else {
            int from = rnd.nextInt(size);
            int to = (from + 1 + rnd.nextInt(size - 1)) % size;
            applyAndRecord(new FeatureMapMoveOperation(id, FEATURE_MAP, entries.get(from), from, to));
            tick(OpKind.FEATUREMAP_MOVE);
        }
    }

    /** Applies a directly-built operation to the local model and records it — the recorder's apply-then-record contract. */
    private void applyAndRecord(AbstractOperation op) {
        op.apply(space.project());
        space.record(op);
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    /** A stable seed element — the shared, never-deleted population that concurrent actors collide on. */
    private ModelElementId seed(Random rnd) {
        return seedIds.get(rnd.nextInt(seedIds.size()));
    }

    private static String pick(String[] pool, Random rnd) {
        return pool[rnd.nextInt(pool.length)];
    }

    /** A value unique across all actors and time — {@code prefix-tag-seq} — so multi-valued datatype adds never duplicate. */
    private String uniqueValue(String prefix) {
        return prefix + "-" + tag + "-" + valueSeq++;
    }

    private void tick(OpKind kind) {
        counts.merge(kind, 1, Integer::sum);
    }
}
