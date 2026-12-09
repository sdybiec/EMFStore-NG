package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Re-records a merge's rerecorded operations as <b>well-formed</b> operations against the state they actually land on
 * (spec §9.3). The {@link Merger}'s Phase-2 rerecord re-applies the kept local operations onto a <i>different</i>
 * incoming base than they were recorded against, so an op can carry a stale {@code oldValue} (an attribute/single-ref
 * set recorded against a value the incoming side changed) or a stale index (a multi-valued add/remove/move whose
 * recorded position no longer lines up). Such an op is still <b>forward</b>-faithful — it reproduces head — but its
 * {@code reverse()} is not: it would restore the stale old value, or remove/re-insert at the wrong position. The
 * merge history is then convergent but not cleanly invertible (was design-note finding #3).
 *
 * <p>{@link #normalizeAndApply} rebuilds each operation so its recorded old value / index equals what the current
 * workspace actually holds, applies it (the rebuilt op has the identical forward effect), and returns it. The
 * committed merge package is then well-formed — every op recorded against the state that precedes it — so reversing
 * the accepted history restores the base exactly, and single-version revert/undo across a merge is precise. When an
 * op was already well-formed (the common, non-contended case) the rebuilt op equals the original, so uncontended
 * merges record an identical package.
 */
final class MergeRerecord {

    private MergeRerecord() {
    }

    /**
     * Rebuilds {@code op} well-formed against {@code ws}, applies it, and returns the rebuilt op — or {@code null} when
     * the op rerecords to a <b>no-op</b> on this state and must be dropped from the merged package. Two shapes drop:
     * <ul>
     *   <li>a <i>multi-valued</i> no-op whose reverse would <b>not</b> be a no-op — a remove of an already-absent value
     *       (forward does nothing, but its reverse re-introduces the value), or a unique add of an already-present value;
     *       dropping these keeps reversing the history faithful. The multi-valued analogue of the redundant-delete drop;
     *   <li>a <i>single-valued</i> no-op (an attribute/single-reference/map set whose new value already equals the
     *       current one) — whose reverse is also a no-op, so dropping is trivially convergence-safe. This makes an
     *       interrupted commit's recovery <b>idempotent</b>: reconciling one's own already-committed change rerecords its
     *       ops to no-ops that drop, instead of leaving them to re-commit as a redundant empty version.
     * </ul>
     */
    static AbstractOperation normalizeAndApply(AbstractOperation op, Project ws) {
        return normalizeAndApply(op, ws, new Echoes());
    }

    /**
     * What applying a bidirectional operation wrote at ends it does not name — on a model that writes them.
     *
     * <h2>Why a merge needs to know</h2>
     * The recorder writes one edit to one end of an {@code eOpposite} pair as an operation per end that moved, and on
     * the neutral model each writes only its own. A live EMF model writes the opposite end itself, so when the merge
     * re-applies such a batch, the first operation of a pair already did the second's work. The second then looked
     * like a no-op — a single reference already set, a unique add of a present value, a remove of an absent one — and
     * was dropped, which on a live model is invisible and on head is half a pair: one user's {@code i1.mentor = i3}
     * with no {@code i1} in {@code i3}'s mentees, and a list order the live model invented (design ledger,
     * 2026-12-09). An operation whose no-op is an echo of an earlier one in the same re-apply is kept, with the old
     * value or position the neutral model holds, because that is the model head is.
     *
     * <p>Observed, never assumed: an operation's far ends are snapshotted before it applies and compared after. On the
     * neutral model nothing moves there, so nothing is recorded and its merges are exactly what they were; a genuine
     * duplicate — present because the other user put it there — is still dropped, because no echo explains it.
     */
    static final class Echoes {
        private final java.util.Map<String, Integer> removed = new java.util.HashMap<>();
        private final java.util.Set<String> added = new java.util.HashSet<>();
        private final java.util.Map<String, ModelElementId> clearedSingle = new java.util.HashMap<>();

        private static String key(ModelElementId element, String feature, ModelElementId value) {
            return element.value() + "\u0000" + feature + "\u0000" + value.value();
        }

        private static String end(ModelElementId element, String feature) {
            return element.value() + "\u0000" + feature;
        }

        boolean takeAdded(ModelElementId element, String feature, ModelElementId value) {
            return added.remove(key(element, feature, value));
        }

        /** The index the value held before an echo removed it, or {@code null} if no echo did. */
        Integer takeRemoved(ModelElementId element, String feature, ModelElementId value) {
            return removed.remove(key(element, feature, value));
        }

        /** The value an echo cleared from a single-valued end, or {@code null}; consumed. */
        ModelElementId takeClearedSingle(ModelElementId element, String feature) {
            return clearedSingle.remove(end(element, feature));
        }

        /** The ends an operation could write besides its own, with their current contents. */
        Map<String, List<ModelElementId>> snapshot(AbstractOperation op, Project ws) {
            Map<String, List<ModelElementId>> ends = new java.util.LinkedHashMap<>();
            if (!(op instanceof com.humanfactor.emf.repository.operation.ReferenceOperation ref)
                    || !ref.bidirectional() || ref.oppositeFeature() == null) {
                return ends;
            }
            List<ModelElementId> targets = new ArrayList<>();
            if (op instanceof SingleReferenceOperation sr) {
                ModelElement owner = ws.element(sr.modelElementId());
                if (owner != null) {
                    targets.addAll(owner.references(sr.featureName()));
                }
                if (sr.newValue() != null) {
                    targets.add(sr.newValue());
                }
            } else if (op instanceof MultiReferenceOperation mr) {
                targets.addAll(mr.values());
            }
            for (ModelElementId target : targets) {
                ModelElement t = ws.element(target);
                if (t == null) {
                    continue;
                }
                List<ModelElementId> far = t.references(ref.oppositeFeature());
                ends.putIfAbsent(end(target, ref.oppositeFeature()), new ArrayList<>(far));
                // A one-to-one or one-to-many pair also takes the target from its previous partner at this end.
                for (ModelElementId partner : far) {
                    ModelElement p = ws.element(partner);
                    if (p != null && !partner.equals(ref.modelElementId())) {
                        ends.putIfAbsent(end(partner, ref.featureName()), new ArrayList<>(p.references(ref.featureName())));
                    }
                }
            }
            return ends;
        }

        /** Records what changed at the snapshotted ends. */
        void record(Map<String, List<ModelElementId>> before, Project ws) {
            for (Map.Entry<String, List<ModelElementId>> e : before.entrySet()) {
                String[] parts = e.getKey().split("\u0000", 2);
                ModelElement element = ws.element(ModelElementId.fromString(parts[0]));
                if (element == null) {
                    continue;
                }
                List<ModelElementId> was = e.getValue();
                List<ModelElementId> now = element.references(parts[1]);
                for (int i = 0; i < was.size(); i++) {
                    if (!now.contains(was.get(i))) {
                        removed.put(key(element.id(), parts[1], was.get(i)), i);
                        clearedSingle.put(end(element.id(), parts[1]), was.get(i));
                    }
                }
                for (ModelElementId value : now) {
                    if (!was.contains(value)) {
                        added.add(key(element.id(), parts[1], value));
                    }
                }
            }
        }
    }

    static AbstractOperation normalizeAndApply(AbstractOperation op, Project ws, Echoes echoes) {
        if (op instanceof CompositeOperation composite) {
            // Each sub-op is normalized against the state the previous sub-ops leave, so the whole composite stays
            // well-formed and its reverse (sub-ops reversed, in reverse order) is faithful. A composite that reduces
            // to no live sub-ops is itself dropped.
            List<AbstractOperation> subs = new ArrayList<>(composite.subOperations().size());
            for (AbstractOperation sub : composite.subOperations()) {
                AbstractOperation rebuilt = normalizeAndApply(sub, ws, echoes);
                if (rebuilt != null) {
                    subs.add(rebuilt);
                }
            }
            return subs.isEmpty() ? null : new CompositeOperation(subs);
        }
        AbstractOperation wellFormed = wellFormed(op, ws, echoes);
        if (wellFormed == null) {
            return null; // a no-op remove of an absent value: drop it (do not apply)
        }
        Object before = edgeToAnAbsentElement(wellFormed, ws) ? featureState(wellFormed, ws) : null;
        Map<String, List<ModelElementId>> ends = echoes.snapshot(wellFormed, ws);
        wellFormed.apply(ws);
        echoes.record(ends, ws);
        return before == null ? wellFormed : whatTheAddDid(wellFormed, before, ws);
    }

    /**
     * An add of an edge to an element this workspace does not hold, judged by what applying it actually did.
     *
     * <h2>Why a model decides this, and not the merge</h2>
     * The incoming span can delete an element a kept local operation adds an edge to. What applying that add does
     * depends on the model. The <b>neutral</b> model stores ids, so it takes the dangling edge, and the merge's dangling
     * scrub then pairs it with a removal, so the package nets to nothing. A <b>live EMF model</b> stores pointers to
     * objects, and there is no object to point to, so the add changes nothing; the scrub, which walks the workspace,
     * then finds nothing to remove, and the package kept an add naming a deleted element. The server refused the next
     * commit with <i>reference to unknown element</i> — and every one after, because the add stayed pending — which
     * stranded the user's other edits with it.
     *
     * <p>So an add that changed nothing is dropped, for the reason this class drops a no-op remove: it contributed
     * nothing to the workspace, and a package should not carry an operation that has stopped meaning anything. A list
     * add that took some of its values is kept with just those. An add that took effect is returned unchanged, so the
     * neutral model's merges are exactly what they were.
     *
     * <p>Decided here, as each operation applies, and not by a pass over the finished package: the first version of
     * this fix did the latter, and dropped an add the same batch later removed, keeping the remove — which reversed
     * into an edge head never had, and broke the torture harnesses' reverse-cancellation oracle. Judged in order, the
     * later remove finds no edge and is dropped as the no-op it is.
     */
    private static AbstractOperation whatTheAddDid(AbstractOperation op, Object before, Project ws) {
        if (op instanceof MultiReferenceOperation m) {
            List<ModelElementId> now = ws.element(m.modelElementId()).references(m.featureName());
            List<ModelElementId> took = new ArrayList<>();
            for (ModelElementId value : m.values()) {
                if (ws.contains(value) || now.contains(value)) {
                    took.add(value);
                }
            }
            if (took.size() == m.values().size()) {
                return op;
            }
            return took.isEmpty() ? null : new MultiReferenceOperation(m.modelElementId(), m.featureName(),
                    m.bidirectional(), m.oppositeFeature(), true, m.index(), took, m.unique());
        }
        return before.equals(featureState(op, ws)) ? null : op;
    }

    /** Whether {@code op} adds an edge, from an element the workspace holds, to one it does not. */
    private static boolean edgeToAnAbsentElement(AbstractOperation op, Project ws) {
        ModelElementId owner;
        List<ModelElementId> targets = new ArrayList<>();
        if (op instanceof MultiReferenceOperation m && m.isAdd()) {
            owner = m.modelElementId();
            targets.addAll(m.values());
        } else if (op instanceof SingleReferenceOperation sr && sr.newValue() != null) {
            owner = sr.modelElementId();
            targets.add(sr.newValue());
        } else if (op instanceof FeatureMapOperation fm && (fm.isAdd() || fm instanceof FeatureMapMoveOperation)
                && fm.entry().isReference()) {
            owner = fm.modelElementId();
            targets.add(fm.entry().value().reference());
        } else if (op instanceof MapOperation mp && mp.newValue() != null) {
            owner = mp.modelElementId();
            if (mp.key() instanceof ModelElementId key) {
                targets.add(key);
            }
            if (mp.newValue().isReference()) {
                targets.add(mp.newValue().reference());
            }
        } else {
            return false;
        }
        if (ws.element(owner) == null) {
            return false; // an edit of an absent owner: the merge's absent-owner pass deals with it
        }
        for (ModelElementId target : targets) {
            if (!ws.contains(target)) {
                return true;
            }
        }
        return false;
    }

    /** A copy of the feature {@code op} writes, as it stands — what an add that did nothing leaves unchanged. */
    private static Object featureState(AbstractOperation op, Project ws) {
        com.humanfactor.emf.repository.operation.FeatureOperation feature =
                (com.humanfactor.emf.repository.operation.FeatureOperation) op;
        ModelElement owner = ws.element(feature.modelElementId());
        if (op instanceof FeatureMapOperation) {
            return new ArrayList<>(owner.featureMap(feature.featureName()));
        }
        if (op instanceof MapOperation) {
            return new java.util.LinkedHashMap<>(owner.mapValues(feature.featureName()));
        }
        return new ArrayList<>(owner.references(feature.featureName()));
    }

    /**
     * The well-formed equivalent of {@code op} against {@code ws} (not yet applied): {@code op} unchanged when it is
     * already well-formed, a rebuilt op with corrected old value / index, or {@code null} to drop a no-op remove of an
     * absent value.
     */
    private static AbstractOperation wellFormed(AbstractOperation op, Project ws, Echoes echoes) {
        if (op instanceof CreateDeleteOperation cd && cd.isDelete()) {
            return recapturedDelete(cd, ws);
        }
        if (!(op instanceof com.humanfactor.emf.repository.operation.FeatureOperation feature)) {
            return op; // a create brings the element it makes, so there is no older state for it to be stale about
        }
        ModelElement element = ws.element(feature.modelElementId());
        if (element == null) {
            return op; // targets a missing element — a no-op on this state; leave as recorded
        }
        String f = feature.featureName();
        if (op instanceof ReparentOperation r) {
            // Both ends are on OTHER elements than modelElementId() (which is the child — the pairing key), so this
            // branch reads the parents directly rather than `element`. The old end has already been rebased onto the
            // incoming span by the Merger, which knows where an incoming reparent put the child; what is left for
            // here is the same index correction every other multi-valued op gets.
            // A reparent that will do NOTHING is dropped, not kept. Both shapes below are no-ops on this state —
            // an end that is gone, or a child that is not where the operation says it was — and a reparent's
            // forward no-op has a reverse that is emphatically not one: it would move the child back out of the
            // container it is actually in. That is precisely the case this class already drops for a multi-valued
            // remove of an absent value, and the reason is the same.
            //
            // Keeping it was the torture harness's one-seed-in-fifty divergence. An actor moved a child out of a
            // parent and then deleted that parent; the client applied the move at record time, while the parent
            // still existed. On every later replay the operation found no old parent and did nothing, so the
            // committed package could not reproduce the edge the client was holding. Dropping it is safe for the
            // usual reason — the operation contributed nothing to this workspace — and honest for the deeper one:
            // a package should not carry an operation that has stopped meaning anything.
            ModelElement from = ws.element(r.oldParent());
            ModelElement to = ws.element(r.newParent());
            if (from == null || to == null) {
                return null;
            }
            int oldIndex = from.references(r.oldFeature()).indexOf(r.child());
            if (oldIndex < 0) {
                return null;
            }
            // A move that would put the child inside itself is dropped on a model that cannot hold the cycle. Each
            // user's move was legal; the merge composed them — one moved X under Y, the other Y under X — and on a
            // live EMF model re-applying the second made a cycle EMF does not refuse, which hung the client walking
            // it. The incoming move is already head, so the kept local one is the one that cannot stand. On the
            // neutral model this is never asked: Project#closesContainmentCycle answers no there, by design.
            if (ws.closesContainmentCycle(r.child(), r.newParent())) {
                return null;
            }
            // Mirror apply()'s arithmetic exactly: the detach happens first, so when both ends are the same list the
            // insertion point is clamped against a list one shorter.
            boolean sameList = r.oldParent().equals(r.newParent()) && r.oldFeature().equals(r.newFeature());
            int room = to.references(r.newFeature()).size() - (sameList ? 1 : 0);
            int newIndex = Math.min(Math.max(r.newIndex(), 0), room);
            if (oldIndex == r.oldIndex() && newIndex == r.newIndex()) {
                return op;
            }
            return new ReparentOperation(r.child(), r.oldParent(), r.oldFeature(), oldIndex,
                    r.newParent(), r.newFeature(), newIndex);
        }
        if (op instanceof AttributeOperation a) {
            Object currentOld = element.getAttribute(f);
            if (Objects.equals(currentOld, a.newValue())) {
                return null; // rerecords to a no-op — the value already equals what this op would set (e.g. an
                // identical concurrent edit, or a lost-ack recommit of one's own change). Drop it, so an interrupted
                // commit's recovery is idempotent rather than a redundant empty version. A single-valued no-op's
                // reverse is a no-op too, so dropping is trivially convergence-safe.
            }
            return new AttributeOperation(a.modelElementId(), f, currentOld, a.newValue());
        }
        if (op instanceof SingleReferenceOperation s) {
            List<ModelElementId> ref = element.references(f);
            ModelElementId currentOld = ref.isEmpty() ? null : ref.get(0);
            // What the neutral model holds here may not be what this model shows: an earlier operation's echo may
            // have set or cleared this end already (see Echoes). Then the operation stays, with the old value the
            // echo replaced, because head writes this end only through it.
            ModelElementId echoedOld = s.bidirectional() ? echoes.takeClearedSingle(s.modelElementId(), f) : null;
            boolean echoedNew = s.bidirectional() && s.newValue() != null
                    && echoes.takeAdded(s.modelElementId(), f, s.newValue());
            if (echoedOld != null || echoedNew) {
                ModelElementId neutralOld = echoedOld != null ? echoedOld : echoedNew ? null : currentOld;
                if (echoedNew && echoedOld == null && !Objects.equals(currentOld, s.newValue())) {
                    neutralOld = currentOld;
                }
                return new SingleReferenceOperation(s.modelElementId(), f, s.bidirectional(), s.oppositeFeature(),
                        neutralOld, s.newValue());
            }
            if (Objects.equals(currentOld, s.newValue())) {
                return null; // rerecords to a no-op — the single reference already points at the target. Drop it (as
                // for the attribute no-op above): idempotent recovery of an already-applied identical set.
            }
            return new SingleReferenceOperation(s.modelElementId(), f, s.bidirectional(), s.oppositeFeature(),
                    currentOld, s.newValue());
        }
        if (op instanceof MReferenceMoveOperation m) { // before MultiReferenceOperation — a move is a subclass
            int[] ix = moveIndices(element.references(f), m.value(), m.oldIndex(), m.newIndex());
            return ix == null ? op : new MReferenceMoveOperation(m.modelElementId(), f, m.value(), ix[0], ix[1]);
        }
        if (op instanceof MultiReferenceOperation mr) {
            List<ModelElementId> ref = element.references(f);
            if (mr.isAdd()) {
                List<ModelElementId> values = mr.values();
                List<ModelElementId> echoed = new ArrayList<>();
                if (mr.bidirectional()) {
                    for (ModelElementId v : values) {
                        if (ref.contains(v) && echoes.takeAdded(mr.modelElementId(), f, v)) {
                            echoed.add(v); // present only as an earlier operation's echo: the neutral model lacks it
                        }
                    }
                }
                if (!echoed.isEmpty()) {
                    // Kept, and placed where the user put it: positioned against the list the neutral model has, which
                    // does not hold the echoed values. A live list moves a present value to the position it is given.
                    List<ModelElementId> neutralRef = new ArrayList<>(ref);
                    neutralRef.removeAll(echoed);
                    int[] ixEcho = listIndex(neutralRef, true, mr.index(), values);
                    return new MultiReferenceOperation(mr.modelElementId(), f, mr.bidirectional(),
                            mr.oppositeFeature(), true, ixEcho[0], values, mr.unique());
                }
                if (mr.unique()) {
                    // A unique reference (every EMF EReference) cannot hold a target twice, so a synthesized add of a
                    // value the reference already holds is a no-op whose reverse would remove the existing occurrence.
                    // Already-present values are trimmed; if none remain the whole add is dropped — the add-analogue
                    // of the double-remove drop below. This is how concurrent identical adds converge to one occurrence
                    // (set-union) rather than a merge-synthesized duplicate the write-through EMF model would reject.
                    // A non-unique reference (mixed/ordered content) keeps every value, as multi-attributes do.
                    List<ModelElementId> absent = new ArrayList<>(values.size());
                    for (ModelElementId v : values) {
                        if (!ref.contains(v) && !absent.contains(v)) {
                            absent.add(v);
                        }
                    }
                    if (absent.isEmpty()) {
                        return null;
                    }
                    values = absent;
                }
                int[] ixAdd = listIndex(ref, true, mr.index(), values);
                return new MultiReferenceOperation(mr.modelElementId(), f, mr.bidirectional(),
                        mr.oppositeFeature(), true, ixAdd[0], values, mr.unique());
            }
            if (removesNothing(ref, mr.index(), mr.values())) {
                if (mr.bidirectional() && mr.values().size() == 1) {
                    Integer at = echoes.takeRemoved(mr.modelElementId(), f, mr.values().get(0));
                    if (at != null) {
                        // Gone only as an earlier operation's echo: the neutral model still holds it, at this index.
                        return new MultiReferenceOperation(mr.modelElementId(), f, mr.bidirectional(),
                                mr.oppositeFeature(), false, at, mr.values(), mr.unique());
                    }
                }
                return null; // double-remove: the value is already gone; drop it
            }
            int[] ix = listIndex(ref, false, mr.index(), mr.values());
            return ix == null ? op : new MultiReferenceOperation(mr.modelElementId(), f, mr.bidirectional(),
                    mr.oppositeFeature(), false, ix[0], mr.values(), mr.unique());
        }
        if (op instanceof MAttributeMoveOperation m) { // before MultiAttributeOperation
            int[] ix = moveIndices(element.attributeValues(f), m.value(), m.oldIndex(), m.newIndex());
            return ix == null ? op : new MAttributeMoveOperation(m.modelElementId(), f, m.value(), ix[0], ix[1]);
        }
        if (op instanceof MultiAttributeOperation ma) {
            List<Object> list = element.attributeValues(f);
            if (ma.isAdd()) {
                List<Object> values = ma.values();
                if (ma.unique()) {
                    // A unique attribute (an EAttribute with isUnique, or a Rubric attribute declared unique) is a set,
                    // so a synthesized add of a value the attribute already holds is a no-op whose reverse would remove
                    // the existing occurrence. Already-present values are trimmed; if none remain the whole add is
                    // dropped — the add-analogue of the double-remove drop, and the mirror of MultiReferenceOperation's
                    // set-union. A non-unique attribute (the default, a bag) keeps every value.
                    List<Object> absent = new ArrayList<>(values.size());
                    for (Object v : values) {
                        if (!list.contains(v) && !absent.contains(v)) {
                            absent.add(v);
                        }
                    }
                    if (absent.isEmpty()) {
                        return null;
                    }
                    values = absent;
                }
                int[] ixAdd = listIndex(list, true, ma.index(), values);
                return new MultiAttributeOperation(ma.modelElementId(), f, true, ixAdd[0], values, ma.unique());
            }
            if (removesNothing(list, ma.index(), ma.values())) {
                return null;
            }
            int[] ix = listIndex(list, false, ma.index(), ma.values());
            return ix == null ? op
                    : new MultiAttributeOperation(ma.modelElementId(), f, false, ix[0], ma.values(), ma.unique());
        }
        if (op instanceof MapOperation mp) {
            MapValue currentOld = element.mapValues(f).get(mp.key());
            if (Objects.equals(currentOld, mp.newValue())) {
                return null; // rerecords to a no-op map put — the key already holds this value. Drop it (as above).
            }
            return new MapOperation(mp.modelElementId(), f, mp.key(), currentOld, mp.newValue());
        }
        if (op instanceof FeatureMapMoveOperation m) { // before FeatureMapOperation
            int[] ix = moveIndices(element.featureMap(f), m.entry(), m.oldIndex(), m.newIndex());
            return ix == null ? op : new FeatureMapMoveOperation(m.modelElementId(), f, m.entry(), ix[0], ix[1]);
        }
        if (op instanceof FeatureMapOperation fm) {
            List<FeatureMapEntry> list = element.featureMap(f);
            List<FeatureMapEntry> one = List.of(fm.entry());
            if (!fm.isAdd() && removesNothing(list, fm.index(), one)) {
                return null;
            }
            if (fm.isAdd() && fm.unique() && list.contains(fm.entry())) {
                // The feature-map twin of the unique multi-valued add above: a member that holds a value at most once
                // already holds this one, so the add is a no-op whose reverse would remove the existing entry. Two users
                // citing the same item, or adding the same note, at once converge on one entry (set-union). Kept, it
                // re-applied onto a live EMF feature map that refused it — "The 'no duplicates' constraint is violated"
                // — and failed the update (design ledger, 2026-12-09).
                return null;
            }
            int[] ix = listIndex(list, fm.isAdd(), fm.index(), one);
            return ix == null ? op
                    : new FeatureMapOperation(fm.modelElementId(), f, fm.isAdd(), ix[0], fm.entry(), fm.unique());
        }
        return op;
    }

    /**
     * A kept delete re-recorded against what it actually removes. Each element the delete names is snapshotted from
     * {@code ws} as it stands now, so the delete's reverse re-creates the merged element rather than the one the local
     * side saw when it recorded the delete.
     *
     * <p><b>A delete's elements are its old value.</b> {@code reverse()} re-creates exactly what the operation carries,
     * so a snapshot taken before a rebase is stale in the same way a feature operation's recorded old value is. That
     * has two consequences, and only the second was ever visible:
     * <ul>
     *   <li>whatever the incoming span did to the element is lost from the reverse — reversing the package restores
     *       the local version, not the head it was committed onto. Reversing the <em>whole</em> history then hides
     *       it, because the incoming span's own reverse runs next and overwrites the stale state;</li>
     *   <li>whatever the local side did to the element <em>and the merge then dropped</em> is resurrected by the
     *       reverse. That one reaches the base. The torture harness found it as an edge from a shared element to a
     *       child whose create had already been reversed: the snapshot held {@code parts=[child]}, and no remaining
     *       operation removed it (design ledger, 2026-09-15, "Defect 2"; fixed 2026-12-08).</li>
     * </ul>
     *
     * <p>An element the workspace no longer holds keeps its recorded snapshot. Removing it is a no-op here, and
     * {@link Merger}'s redundant-delete drop takes it out of the package when the incoming span deleted it. When every
     * snapshot already matches, the delete is returned as the same instance, so an uncontended merge records an
     * identical package — this class's standing promise.
     */
    private static AbstractOperation recapturedDelete(CreateDeleteOperation delete, Project ws) {
        List<ModelElement> recorded = delete.elements();
        List<ModelElement> current = new ArrayList<>(recorded.size());
        boolean stale = false;
        for (ModelElement element : recorded) {
            ModelElement now = ws.element(element.id());
            if (now == null || now.equals(element)) {
                current.add(element);
            } else {
                current.add(now.deepCopy());
                stale = true;
            }
        }
        return stale ? new CreateDeleteOperation(current, true) : delete;
    }

    /**
     * The corrected {@code [index]} for a multi-valued add/remove against {@code list}, or {@code null} to keep the op
     * unchanged. An add clamps its insertion index to the list bounds. A remove is made positional: if the recorded
     * block already matches it is kept, else a single value is relocated to its actual position; a non-contiguous
     * multi-remove (which the well-behaved recorders never emit) is left as recorded.
     */
    /** Whether removing {@code values} from {@code list} (at {@code index} or by value) would change nothing. */
    private static boolean removesNothing(List<?> list, int index, List<?> values) {
        int size = list.size();
        int clamped = Math.min(Math.max(index, 0), size);
        int end = Math.min(clamped + values.size(), size);
        if (list.subList(clamped, end).equals(values)) {
            return false; // the recorded block is present at its position
        }
        for (Object v : values) {
            if (list.contains(v)) {
                return false; // at least one value is present, so the remove does something
            }
        }
        return true;
    }

    private static int[] listIndex(List<?> list, boolean isAdd, int index, List<?> values) {
        int size = list.size();
        if (isAdd) {
            return new int[] {Math.min(Math.max(index, 0), size)};
        }
        int clamped = Math.min(Math.max(index, 0), size);
        int end = Math.min(clamped + values.size(), size);
        if (list.subList(clamped, end).equals(values)) {
            return new int[] {clamped}; // recorded block already lines up — positional
        }
        if (values.size() == 1) {
            int actual = list.indexOf(values.get(0));
            return actual < 0 ? null : new int[] {actual};
        }
        return null; // non-contiguous multi-remove: leave as recorded (not produced by the recorders)
    }

    /**
     * The corrected {@code [oldIndex, newIndex]} for a move of {@code value} against {@code list}, or {@code null} to
     * keep the op unchanged (the value is absent). {@code oldIndex} is where the value actually sits; {@code newIndex}
     * is clamped to the post-removal bounds, matching how the move applies.
     */
    private static int[] moveIndices(List<?> list, Object value, int oldIndex, int newIndex) {
        int size = list.size();
        int actualOld = oldIndex >= 0 && oldIndex < size && Objects.equals(list.get(oldIndex), value)
                ? oldIndex : list.indexOf(value);
        if (actualOld < 0) {
            return null;
        }
        int actualNew = Math.min(Math.max(newIndex, 0), size - 1);
        return new int[] {actualOld, actualNew};
    }
}
