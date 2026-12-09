package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.conflict.Conflict;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureMapMoveOperation;
import com.humanfactor.emf.repository.operation.FeatureMapOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.operation.MapOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Operation-based two-phase merge (spec §9).
 *
 * <p><b>Phase 1 — decisions.</b> Hard conflicts between the local pending and incoming
 * operations are grouped into {@link Decision}s (connected components of the
 * conflict graph). Soft conflicts are auto-merged.
 *
 * <p><b>Phase 2 — rerecording.</b> After the caller's {@link HeadlessMergePolicy}
 * resolves each decision, the workspace is rewound (local pending reversed), the
 * incoming operations are applied, and the kept local operations are re-applied on top
 * (spec §9.2). Rejected operations — and, transitively, any local operation that
 * requires a rejected one — are dropped. The kept operations become the new pending
 * list.
 *
 * <p><b>Phase 2b — integrity reconciliation.</b> A delete is authoritative across elements. After rerecording, any
 * reference left naming an element the merge deleted is scrubbed (delete-vs-reference); a kept local delete the
 * incoming span already applied is dropped from the new pending list (concurrent double-delete); and a kept local
 * <b>edit of an element the merge deleted</b> is dropped too (delete-vs-edit, where a policy kept the local side).
 * All three keep the merged pending a <b>server-valid, dangling-free</b> change package, so the rebased commit is
 * accepted and every replica converges to the same referentially-consistent state — without them the commit
 * validator refuses the whole batch and strands every other edit in it.
 *
 * <p><b>A project's settings.</b> When the project carries a reserved settings model (design note
 * {@code docs/design/reserved-settings-model.md}), each merge reads it as committed at the incoming head, never from
 * the local pending edits. Its order and key rules are laid over this merger's detector for that merge, its joins
 * settle the value conflicts they name ahead of the caller's policy, and a decision that touches the settings
 * themselves is settled by none of that: a person answers it ({@link HeadlessMergePolicy#asksAPerson}) or the merge
 * aborts. The rules are keyed by feature name, as every per-feature policy here is, so a rule naming one of the
 * settings model's own features ({@code rules}, say) governs detection on that feature too; joins cannot reach a
 * settings decision, and the only detection rules that could are an order relaxation on a list whose order means
 * nothing and a key, which only raises. A project without settings merges exactly as before.
 *
 * <p>On abort the workspace is left untouched.
 */
public final class Merger {

    private final ConflictDetector detector;

    public Merger() {
        this(new ConflictDetector(new FineGrainedConflictStrategy()));
    }

    public Merger(ConflictDetector detector) {
        this.detector = detector;
    }

    public MergeResult merge(Project workspace, List<AbstractOperation> local,
                             List<AbstractOperation> incoming, HeadlessMergePolicy policy) {
        return merge(workspace, local, incoming, policy, null, null);
    }

    /**
     * As {@link #merge(Project, List, List, HeadlessMergePolicy)}, stamping every decision with the two sides' commit
     * times — when the local edits and the incoming version were authored — so a {@link TimeBasedLwwPolicy} (ADR 0009
     * Tier B) can keep the later writer. The two times apply to the whole local/incoming batch (per-operation commit
     * metadata is a future refinement); pass {@code null} for either to leave that side's metadata unset.
     */
    public MergeResult merge(Project workspace, List<AbstractOperation> local,
                             List<AbstractOperation> incoming, HeadlessMergePolicy policy,
                             Instant localCommitTime, Instant incomingCommitTime) {
        return merge(workspace, local, incoming, incoming, policy, localCommitTime, incomingCommitTime);
    }

    /**
     * As {@link #merge(Project, List, List, HeadlessMergePolicy, Instant, Instant)}, but with the incoming span split
     * into two roles. {@code incoming} is the view used for conflict <b>detection</b> — canonize it to shed spurious
     * conflicts (spec §8.2 keeps that conservative). {@code incomingApply} is the span applied <b>verbatim</b> in the
     * Phase 2 rerecord: it must be the server's exact base→head operation sequence, because replaying it on the
     * rewound workspace (which is at {@code base}) has to reproduce {@code head} by construction. These differ when a
     * rebased commit carries an index-bearing op whose recorded index no longer matches the state it lands on: the
     * canonized detection view may safely collapse it, but a canonized <i>apply</i> would be non-semantics-preserving
     * and diverge the replica (the ordered-list convergence defect the torture harness surfaced). Pass the same list
     * for both when there is no such distinction.
     */
    public MergeResult merge(Project workspace, List<AbstractOperation> local,
                             List<AbstractOperation> incoming, List<AbstractOperation> incomingApply,
                             HeadlessMergePolicy policy, Instant localCommitTime, Instant incomingCommitTime) {
        // The project's settings, as committed at the head being merged in -- never the local pending edits, so an
        // unpushed loosening cannot decide how its own sync resolves. A plain read when neither side touches them.
        Optional<ProjectSettings> settings = ProjectSettings.atIncomingHead(workspace, local, incomingApply);
        ConflictDetector detector = settings.filter(ProjectSettings::declaresDetectionRules)
                .map(s -> this.detector.withFeaturePolicy(s::overlay))
                .orElse(this.detector);
        HeadlessMergePolicy domainPolicy = settings.map(ProjectSettings::joinKinds).filter(j -> !j.isEmpty())
                .<HeadlessMergePolicy>map(j -> new JoinMergePolicy(featureJoins(j), policy))
                .orElse(policy);

        ConflictResult conflicts = detector.detect(incoming, local);
        List<Decision> decisions = buildDecisions(conflicts, local, localCommitTime, incomingCommitTime);

        // Phase 1: resolve decisions (may abort without touching the workspace).
        Set<AbstractOperation> rejected = identitySet();
        List<AbstractOperation> synthesized = new ArrayList<>();
        try {
            for (Decision decision : decisions) {
                MergeResolution resolution;
                if (touchesSettings(decision)) {
                    // A project's settings never decide how a merge of the settings resolves: no rule settles one of
                    // these, the caller's included, and the project's own joins do not apply to it. A person answers,
                    // or the merge aborts here, in phase 1, with the workspace untouched.
                    if (!policy.asksAPerson()) {
                        return MergeResult.aborted(decisions);
                    }
                    resolution = policy.resolve(decision);
                } else {
                    resolution = domainPolicy.resolve(decision);
                }
                if (resolution.choice() == MergeChoice.ACCEPT_INCOMING) {
                    rejected.addAll(decision.localOperations());
                }
                synthesized.addAll(resolution.synthesizedOperations()); // Tier C: applied on top of the incoming base
            }
        } catch (MergeAbortedException aborted) {
            return MergeResult.aborted(decisions);
        }
        closeRejectionUnderRequires(detector, rejected, local);

        List<AbstractOperation> kept = new ArrayList<>();
        for (AbstractOperation op : local) {
            if (!rejected.contains(op)) {
                kept.add(op);
            }
        }

        // Phase 2: rerecord — rewind local, apply the raw incoming span (reproduces head), re-apply kept local, then
        // any synthesized (Tier C) ops. The applied span is incomingApply, not the canonized detection view.
        for (int i = local.size() - 1; i >= 0; i--) {
            local.get(i).reverse().apply(workspace);
        }
        Set<ModelElementId> beforeIncoming = idSet(workspace);
        for (AbstractOperation op : incomingApply) {
            op.apply(workspace);
        }
        Set<ModelElementId> afterIncoming = idSet(workspace); // exactly the state the kept local ops replay onto
        Set<ModelElementId> deletedByIncoming = new LinkedHashSet<>(beforeIncoming);
        deletedByIncoming.removeAll(afterIncoming); // ids the incoming span removed (net of any it re-created)
        // Re-record the kept local ops well-formed against the rebased state (spec §9.3): the same forward effect,
        // but with old values / indices corrected to what the workspace now holds, so the committed merge package is
        // cleanly invertible (design note finding #3). Uncontended ops rebuild to themselves.
        Map<ModelElementId, ReparentOperation> movedByIncoming = reparentsByChild(incomingApply);
        List<AbstractOperation> rerecorded = new ArrayList<>(kept.size());
        for (AbstractOperation op : kept) {
            rerecorded.add(MergeRerecord.normalizeAndApply(rebaseOntoIncomingReparent(op, movedByIncoming), workspace));
        }
        for (AbstractOperation op : synthesized) {
            op.apply(workspace);
        }

        // Phase 2b: reconcile cross-element integrity so the merged pending is a server-valid, dangling-free package
        // (spec §9.3) — a delete is authoritative. Scrub any reference left naming an element the merge deleted
        // (delete-vs-reference: otherwise a dangling id replicates to every replica), and drop a kept local delete the
        // incoming span already applied (concurrent double-delete: otherwise the server's commit validator rejects the
        // whole package with "delete of unknown element"). Both keep workspace == head-after-mergedPending: a dropped
        // redundant delete is a no-op on head too, and each scrub is applied to the workspace and carried in pending.
        List<AbstractOperation> reconciliation = scrubDanglingReferences(workspace);
        List<AbstractOperation> mergedPending =
                new ArrayList<>(rerecorded.size() + synthesized.size() + reconciliation.size());
        // "Is this operation's owner still there?" has to be asked about the state the operation REPLAYS ONTO, not
        // about the state the whole package leaves behind. Those differ whenever the package deletes an element it
        // also edits earlier, and the difference is not cosmetic: an edit made while its owner was alive is not a
        // no-op, so dropping it removes an effect the workspace actually has.
        //
        // It stayed invisible until a reparent existed, because until then the later delete erased the earlier
        // edit either way — the child went down with its parent. A reparent breaks that, by carrying the edit's
        // effect to a container the delete does not touch. Found by the torture harness: an actor put a child in a
        // parent, moved it out, then deleted the parent; the add was dropped as "an edit of a deleted element", the
        // reparent it fed was kept, and on replay the reparent had nothing to move.
        Set<ModelElementId> live = new LinkedHashSet<>(afterIncoming);
        Set<ModelElementId> reachable = new LinkedHashSet<>(afterIncoming); // tracked separately: see below
        Set<Edge> scrubbed = edgesOf(reconciliation);
        for (AbstractOperation op : rerecorded) {
            AbstractOperation stripped = stripRedundantDeletes(op, deletedByIncoming);
            if (stripped != null) {
                stripped = dropEditsOfAbsentOwners(stripped, live);
            }
            if (stripped != null) {
                stripped = dropEdgesTheWorkspaceCouldNotHold(stripped, reachable, scrubbed);
            }
            if (stripped != null) {
                mergedPending.add(stripped);
            }
        }
        mergedPending.addAll(synthesized);
        mergedPending.addAll(reconciliation);
        return MergeResult.merged(decisions, mergedPending);
    }

    /**
     * Rebases a kept local {@link ReparentOperation} onto the container the <b>incoming</b> span left its child in,
     * descending into composites.
     *
     * <h2>Why this is needed, and why nothing else needed it</h2>
     * Every other kept operation overwrites the incoming side where they contend: a single-reference set writes its
     * target whatever the incoming set wrote, a multi-valued add adds. A reparent cannot, because <em>it names the
     * container it is leaving</em>. After the incoming span moved the child to a third parent, a kept local reparent
     * still says "take it out of {@code old}" — and the child is no longer there. Applying it is a no-op, so the
     * accepted local side silently loses and the child stays where the rejected side put it. That is a graded
     * decision whose resolution does not happen: strictly worse than the ungraded gap it replaced, because a human
     * was asked and their answer was dropped.
     *
     * <h2>Why the incoming span, and not a scan of the workspace</h2>
     * "Where is the child now" is answerable by scanning every reference list for it, and that answer would be
     * wrong: a plain, non-containment reference to the child is indistinguishable from the list that holds it, and
     * this class has no {@code ContainmentPolicy} to tell them apart. The incoming span is <b>exact</b> — an
     * incoming {@link ReparentOperation} says precisely where it put the child, by construction. When the incoming
     * span contains no reparent of this child, nothing is rewritten and the operation keeps the tolerance every
     * other operation has for landing on a state that moved on.
     *
     * <p>The rewritten operation is the merged package's record of the move, so the committed version reads
     * {@code theirs → mine} rather than {@code old → mine}: well formed against head, and cleanly invertible, which
     * is the same property {@link MergeRerecord} exists to keep. Only the old end is rewritten; where the local
     * side wanted the child to go is the decision, and is never touched.
     *
     * <p>An incoming reparent that {@link ReparentOperation#agreesWith agrees} with the local one is left alone: the
     * two sides chose the same destination, the detector graded no conflict, and rebasing would rewrite a
     * rerecord-to-no-op into an operation that moves the child out of the place both sides just agreed on.
     */
    private static AbstractOperation rebaseOntoIncomingReparent(AbstractOperation op,
                                                                Map<ModelElementId, ReparentOperation> moved) {
        if (moved.isEmpty()) {
            return op;
        }
        if (op instanceof CompositeOperation composite) {
            List<AbstractOperation> subs = new ArrayList<>(composite.subOperations().size());
            for (AbstractOperation sub : composite.subOperations()) {
                subs.add(rebaseOntoIncomingReparent(sub, moved));
            }
            return new CompositeOperation(subs);
        }
        if (!(op instanceof ReparentOperation local)) {
            return op;
        }
        ReparentOperation incoming = moved.get(local.child());
        if (incoming == null || incoming.agreesWith(local)) {
            return op;
        }
        return new ReparentOperation(local.child(), incoming.newParent(), incoming.newFeature(), incoming.newIndex(),
                local.newParent(), local.newFeature(), local.newIndex());
    }

    /**
     * Every child an incoming {@link ReparentOperation} moved, mapped to the last operation that moved it —
     * "last" because a span may move one child more than once and only the final destination is where it ended up.
     */
    private static Map<ModelElementId, ReparentOperation> reparentsByChild(List<AbstractOperation> span) {
        Map<ModelElementId, ReparentOperation> moved = new LinkedHashMap<>();
        collectReparents(span, moved);
        return moved;
    }

    /** In document order, so a child moved twice maps to the second move rather than whichever nesting won. */
    private static void collectReparents(List<AbstractOperation> span, Map<ModelElementId, ReparentOperation> into) {
        for (AbstractOperation op : span) {
            if (op instanceof CompositeOperation composite) {
                collectReparents(composite.subOperations(), into);
            } else if (op instanceof ReparentOperation r) {
                into.put(r.child(), r);
            }
        }
    }

    /**
     * Drops a kept local operation that edits an element the merge deleted, descending into composites.
     *
     * <p><b>The shape.</b> One actor edits an element; another deletes it. The detector raises a decision, and a
     * policy that keeps the local side leaves an operation whose <em>owner</em> no longer exists. Applying it is
     * already a no-op — there is nothing to apply it to — but carrying it in the package is not: the server's
     * commit validator refuses the whole batch with "operation on unknown element (use before create)", stranding
     * every other edit in it. Dropping the operation is the only sayable outcome; the alternative would be to
     * resurrect an element the merge decided was deleted.
     *
     * <p>This is the same rule as the sibling reconciliations above, applied one step further out: a delete is
     * authoritative across elements, so it is authoritative over edits <em>to</em> the element as well as over
     * references <em>to</em> it. Because the operation was a no-op on the workspace, dropping it preserves
     * {@code workspace == head-after-mergedPending}.
     *
     * <p><b>Only feature operations.</b> A {@link CreateDeleteOperation} brings its own elements, so a create
     * inside the same composite is kept and the element it makes is present for anything that follows it — which
     * is exactly the create-into-a-deleted-parent case: the creation survives as a root and only the link into
     * the vanished parent is dropped.
     *
     * <p>This was reachable long before containment existed, and was masked: the torture generator only ever
     * edits <em>stable seed</em> elements, which are never deleted, so no run ever produced an edit whose owner a
     * concurrent actor could remove. Giving a deletable element children was the first workload that did.
     */
    private static AbstractOperation dropEditsOfAbsentOwners(AbstractOperation op, Set<ModelElementId> live) {
        if (op instanceof CompositeOperation composite) {
            List<AbstractOperation> kept = new ArrayList<>();
            for (AbstractOperation sub : composite.subOperations()) {
                AbstractOperation keptSub = dropEditsOfAbsentOwners(sub, live); // in order: a create here is
                if (keptSub != null) {                                          // visible to the sub-ops after it
                    kept.add(keptSub);
                }
            }
            return kept.isEmpty() ? null : new CompositeOperation(kept);
        }
        if (op instanceof CreateDeleteOperation cd) {
            for (ModelElement element : cd.elements()) {
                if (cd.isDelete()) {
                    live.remove(element.id());
                } else {
                    live.add(element.id());
                }
            }
            return op;
        }
        if (op instanceof FeatureOperation feature && !live.contains(feature.modelElementId())) {
            return null;
        }
        return op;
    }

    private static Set<ModelElementId> idSet(Project project) {
        Set<ModelElementId> ids = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ids.add(id);
        }
        return ids;
    }

    /**
     * Drops any delete of an element the incoming span already deleted, descending into composites (a well-behaved
     * delete is recorded as a composite of inbound-reference scrubs plus the delete, so the redundant delete can be
     * nested). Returns the operation unchanged, a composite with the redundant deletes removed, or {@code null} to
     * drop it entirely. The delete already applied as a no-op on the merged workspace (the element was gone), so
     * dropping it from pending keeps workspace == head-after-mergedPending while making the package server-valid.
     */
    private static AbstractOperation stripRedundantDeletes(AbstractOperation op, Set<ModelElementId> deletedByIncoming) {
        if (op instanceof CreateDeleteOperation cd && cd.isDelete()) {
            // Per ELEMENT, not per operation. This tested deletedByIncoming.contains(cd.modelElementId()) — the
            // head — so a delete was dropped only when its FIRST element had already gone. Two actors deleting
            // exactly the same thing were fine; one deleting a subtree while the other deleted a member of it was
            // not: the head survived the test, the whole operation was kept, and the re-commit named a child the
            // incoming span had already removed. `delete of unknown element: child`, and per Canonization's own
            // javadoc that refusal strands every other edit in the batch.
            //
            // Narrowing is sound for the same reason dropping was: every element removed here is one head has
            // already lost, so deleting it again is a no-op there. workspace == head-after-mergedPending holds.
            List<ModelElement> stillPresent = new ArrayList<>();
            for (ModelElement element : cd.elements()) {
                if (!deletedByIncoming.contains(element.id())) {
                    stillPresent.add(element);
                }
            }
            if (stillPresent.isEmpty()) {
                return null;
            }
            return stillPresent.size() == cd.elements().size() ? op : new CreateDeleteOperation(stillPresent, true);
        }
        if (op instanceof CompositeOperation composite) {
            List<AbstractOperation> kept = new ArrayList<>();
            for (AbstractOperation sub : composite.subOperations()) {
                AbstractOperation stripped = stripRedundantDeletes(sub, deletedByIncoming);
                if (stripped != null) {
                    kept.add(stripped);
                }
            }
            return kept.isEmpty() ? null : new CompositeOperation(kept);
        }
        return op;
    }

    /** One edge, as a scrub removes it: the element holding it, the feature, and the element it names. */
    private record Edge(ModelElementId owner, String feature, ModelElementId target) {
    }

    /** The edges the dangling scrub removed, so a kept add it already paired with a removal can be told apart. */
    private static Set<Edge> edgesOf(List<AbstractOperation> scrubs) {
        Set<Edge> edges = new LinkedHashSet<>();
        for (AbstractOperation op : scrubs) {
            if (op instanceof MultiReferenceOperation m) {
                for (ModelElementId target : m.values()) {
                    edges.add(new Edge(m.modelElementId(), m.featureName(), target));
                }
            } else if (op instanceof FeatureMapOperation fm && fm.entry().isReference()) {
                edges.add(new Edge(fm.modelElementId(), fm.featureName(), fm.entry().value().reference()));
            } else if (op instanceof MapOperation mp) {
                if (mp.key() instanceof ModelElementId key) {
                    edges.add(new Edge(mp.modelElementId(), mp.featureName(), key));
                }
                if (mp.oldValue() != null && mp.oldValue().isReference()) {
                    edges.add(new Edge(mp.modelElementId(), mp.featureName(), mp.oldValue().reference()));
                }
            }
        }
        return edges;
    }

    /**
     * Drops the part of a kept local operation that adds an edge to an element the merge deleted, when the workspace
     * never held that edge — descending into composites.
     *
     * <h2>Why the scrub above does not cover it</h2>
     * The scrub finds dangling edges by walking the merged workspace, which assumes the workspace holds whatever the
     * kept operations wrote. The neutral model does: re-applying a local add of an edge to a deleted element leaves a
     * dangling entry, the scrub finds it, and the package carries the add and its removal, which net to nothing. A
     * <b>live EMF model cannot</b>: an edge is a pointer to an object, and there is no object to point to, so
     * re-applying the add changes nothing and the scrub finds nothing to remove. The merged pending then kept an add
     * naming a deleted element, and the server refused the next commit with <i>reference to unknown element</i> —
     * and every commit after it, because the add stayed pending, stranding the user's other edits with it. Found by
     * the journal's live-model property test through a feature-map citation; list entries, single references and map
     * values failed the same way.
     *
     * <h2>Why dropping is exact</h2>
     * The add did nothing to the workspace, so dropping it keeps {@code workspace == head-after-mergedPending}: head
     * never gets the edge either. And it is the outcome the neutral model reaches by another road — an add and its
     * removal — which is why an edge the scrub <em>did</em> remove is left alone: there the workspace held it, and the
     * pair is already in the package. Only additions are considered. A removal naming a deleted element is either a
     * scrub's own or was already handled by the redundant-delete and absent-owner passes above.
     *
     * <h2>Present when, exactly</h2>
     * {@code present} is the set of elements as the operation <em>replays onto</em>, and is advanced as creates and
     * deletes go by — the rule {@link #dropEditsOfAbsentOwners} states for owners holds for targets too. The first
     * version asked about the state the whole package leaves behind, and dropped a local add of a child the same
     * package later deleted with its parent: the child existed when the add replayed, so the edge was real, and
     * {@code AKeptDeleteCarriesTheStateItRemovesTest} caught the package no longer reversing to head.
     */
    private static AbstractOperation dropEdgesTheWorkspaceCouldNotHold(AbstractOperation op,
                                                                      Set<ModelElementId> present, Set<Edge> scrubbed) {
        if (op instanceof CreateDeleteOperation cd) {
            for (ModelElement element : cd.elements()) {
                if (cd.isDelete()) {
                    present.remove(element.id());
                } else {
                    present.add(element.id());
                }
            }
            return op;
        }
        if (op instanceof CompositeOperation composite) {
            List<AbstractOperation> kept = new ArrayList<>();
            boolean changed = false;
            for (AbstractOperation sub : composite.subOperations()) {
                AbstractOperation keptSub = dropEdgesTheWorkspaceCouldNotHold(sub, present, scrubbed);
                changed |= keptSub != sub;
                if (keptSub != null) {
                    kept.add(keptSub);
                }
            }
            return !changed ? op : kept.isEmpty() ? null : new CompositeOperation(kept);
        }
        if (op instanceof MultiReferenceOperation m && m.isAdd()) {
            List<ModelElementId> held = new ArrayList<>();
            for (ModelElementId target : m.values()) {
                if (holdable(m.modelElementId(), m.featureName(), target, present, scrubbed)) {
                    held.add(target);
                }
            }
            if (held.size() == m.values().size()) {
                return op;
            }
            return held.isEmpty() ? null : new MultiReferenceOperation(m.modelElementId(), m.featureName(),
                    m.bidirectional(), m.oppositeFeature(), true, m.index(), held, m.unique());
        }
        if (op instanceof SingleReferenceOperation sr && sr.newValue() != null) {
            return holdable(sr.modelElementId(), sr.featureName(), sr.newValue(), present, scrubbed) ? op : null;
        }
        if (op instanceof FeatureMapOperation fm && (fm.isAdd() || fm instanceof FeatureMapMoveOperation)
                && fm.entry().isReference()) {
            return holdable(fm.modelElementId(), fm.featureName(), fm.entry().value().reference(), present, scrubbed)
                    ? op : null;
        }
        if (op instanceof MapOperation mp && mp.newValue() != null) {
            boolean keyHeld = !(mp.key() instanceof ModelElementId key)
                    || holdable(mp.modelElementId(), mp.featureName(), key, present, scrubbed);
            boolean valueHeld = !mp.newValue().isReference()
                    || holdable(mp.modelElementId(), mp.featureName(), mp.newValue().reference(), present, scrubbed);
            return keyHeld && valueHeld ? op : null;
        }
        return op;
    }

    /** Whether an edge to {@code target} is one the workspace can hold, or held until the scrub removed it. */
    private static boolean holdable(ModelElementId owner, String feature, ModelElementId target,
                                    Set<ModelElementId> present, Set<Edge> scrubbed) {
        return present.contains(target) || scrubbed.contains(new Edge(owner, feature, target));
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
    private static List<AbstractOperation> scrubDanglingReferences(Project workspace) {
        Set<ModelElementId> present = idSet(workspace);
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

    /** Groups hard conflicts into decisions (connected components of the conflict graph), stamped with commit times. */
    private List<Decision> buildDecisions(ConflictResult conflicts, List<AbstractOperation> local,
                                          Instant localCommitTime, Instant incomingCommitTime) {
        Set<AbstractOperation> localSet = identitySet();
        localSet.addAll(local);

        Map<AbstractOperation, List<AbstractOperation>> adjacency = new IdentityHashMap<>();
        List<Conflict> hard = conflicts.conflicts().stream()
                .filter(c -> c.severity() == Severity.HARD).collect(java.util.stream.Collectors.toList());
        for (Conflict c : hard) {
            adjacency.computeIfAbsent(c.local(), k -> new ArrayList<>()).add(c.incoming());
            adjacency.computeIfAbsent(c.incoming(), k -> new ArrayList<>()).add(c.local());
        }

        Set<AbstractOperation> visited = identitySet();
        List<Decision> decisions = new ArrayList<>();
        for (Conflict c : hard) {
            for (AbstractOperation seed : List.of(c.local(), c.incoming())) {
                if (!visited.add(seed)) {
                    continue;
                }
                List<AbstractOperation> localOps = new ArrayList<>();
                List<AbstractOperation> incomingOps = new ArrayList<>();
                Deque<AbstractOperation> queue = new ArrayDeque<>();
                queue.add(seed);
                while (!queue.isEmpty()) {
                    AbstractOperation op = queue.poll();
                    (localSet.contains(op) ? localOps : incomingOps).add(op);
                    for (AbstractOperation n : adjacency.getOrDefault(op, List.of())) {
                        if (visited.add(n)) {
                            queue.add(n);
                        }
                    }
                }
                decisions.add(new Decision(localOps, incomingOps, localCommitTime, incomingCommitTime));
            }
        }
        return decisions;
    }

    /** A rejected operation drags with it any local operation that requires it (spec §8.4). */
    private static void closeRejectionUnderRequires(ConflictDetector detector, Set<AbstractOperation> rejected,
                                                    List<AbstractOperation> local) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (AbstractOperation op : local) {
                if (rejected.contains(op)) {
                    continue;
                }
                for (AbstractOperation r : new ArrayList<>(rejected)) {
                    if (op != r && detector.requires(op, r)) {
                        rejected.add(op);
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    /** Whether any operation on either side of {@code decision} touches the settings subtree. */
    private static boolean touchesSettings(Decision decision) {
        return Settings.touchesAny(decision.localOperations()) || Settings.touchesAny(decision.incomingOperations());
    }

    /**
     * The project's declared joins as a {@link FeatureJoins}. The four kinds are the client kit's
     * {@code RegisterJoin} values one for one, with the same semantics: the kit is not on the core's classpath, so
     * they are restated here from the core's own {@link JoinSemilattices}, and {@code RegisterJoinTest} and this
     * class's tests pin both to the same behaviour.
     */
    private static FeatureJoins featureJoins(Map<String, String> kinds) {
        FeatureJoins.Builder builder = FeatureJoins.builder();
        kinds.forEach((feature, kind) -> {
            switch (kind) {
                case "MAX" -> builder.join(feature, (Object a, Object b) -> compare(a, b) >= 0 ? a : b);
                case "MIN" -> builder.join(feature, (Object a, Object b) -> compare(a, b) <= 0 ? a : b);
                case "OR" -> builder.join(feature, JoinSemilattices.booleanOr());
                case "AND" -> builder.join(feature, JoinSemilattices.booleanAnd());
                default -> { } // an unknown kind is refused at commit; a reader skips it
            }
        });
        return builder.build();
    }

    @SuppressWarnings("unchecked")
    private static int compare(Object a, Object b) {
        return ((Comparable<Object>) a).compareTo(b); // a MAX/MIN declarer asserts comparable values, as RegisterJoin
    }

    private static Set<AbstractOperation> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }
}
