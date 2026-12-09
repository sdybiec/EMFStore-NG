package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.conflict.Conflict;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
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
import com.humanfactor.emf.repository.operation.MReferenceMoveOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.ReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.operation.ReparentOperation;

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
import java.util.Objects;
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
        closeRejectionOverPairs(rejected, local);

        List<AbstractOperation> kept = new ArrayList<>();
        for (AbstractOperation op : local) {
            if (!rejected.contains(op)) {
                kept.add(op);
            }
        }

        // Phase 2: rerecord — rewind local, apply the raw incoming span (reproduces head), re-apply kept local, then
        // any synthesized (Tier C) ops. The applied span is incomingApply, not the canonized detection view.
        rewind(local, workspace);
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
        MergeRerecord.Echoes echoes = new MergeRerecord.Echoes(); // one re-apply: see Echoes
        for (AbstractOperation op : kept) {
            AbstractOperation rebased = rebaseOntoIncomingReparent(op, movedByIncoming);
            AbstractOperation applied = MergeRerecord.normalizeAndApply(rebased, workspace, echoes);
            rerecorded.add(applied);
            AbstractOperation release = releaseOfAnOverwrittenPartner(rebased, applied, workspace, incomingApply, local);
            if (release != null) {
                rerecorded.add(MergeRerecord.normalizeAndApply(release, workspace, echoes));
            }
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
        List<AbstractOperation> reconciliation = DanglingEdges.scrub(workspace);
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
        for (AbstractOperation op : rerecorded) {
            AbstractOperation stripped = stripRedundantDeletes(op, deletedByIncoming);
            if (stripped != null) {
                stripped = dropEditsOfAbsentOwners(stripped, live);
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

    /**
     * <b>Undoes the local batch on the workspace, restoring every edge it removed even when its target was gone at that
     * step.</b>
     *
     * <p>Reversing last-first is exact on the neutral model, which stores an edge as an id whether or not the element
     * is there. A live model cannot hold an edge to an element it does not have, and in a batch that deletes an element
     * and then removes the edges to it — what the commit-time scrub records — the edges are reversed first, while the
     * element is still deleted, and came back as nothing. The re-apply then found no edges to remove and dropped the
     * scrub, the retried commit's scrub found no referrers, and head kept every edge to the deleted element while the
     * user's own model had none (design ledger, 2026-12-09: found by the well-formedness spike, reproduced by
     * {@code ACutItemLeavesNoDanglingReferenceAtHeadTest}).
     *
     * <p>So an edge a reversal should have restored and did not is restored again once the whole batch is undone, when
     * every element the batch deleted is back. Observed, not assumed: on the neutral model every edge lands the first
     * time, nothing is deferred, and its merges are what they were. What goes back is what a neutral shadow of the
     * feature, undone alongside, holds. The first version clamped the position the reversal recorded, which the
     * operations undone after it had shifted: the merge then re-recorded the batch's feature-map removals against the
     * wrong order, and head kept entries naming deleted elements (referrer-index seed 4). It also checked a composite's
     * edges after the whole composite, which counted an edge a later part of it took back as missed, and restored it on
     * the neutral model too ({@code PowerCutTortureTest}, seed 3).
     */
    private static void rewind(List<AbstractOperation> local, Project workspace) {
        InMemoryProject shadow = shadowOfEdgesToDeletedTargets(local, workspace);
        Map<String, FeatureOperation> missed = new LinkedHashMap<>();
        for (int i = local.size() - 1; i >= 0; i--) {
            // One primitive at a time, and each edge checked the moment it is written: inside a composite a later
            // operation may legitimately take back what an earlier one wrote, and that is not a miss.
            for (AbstractOperation back : flatten(List.of(local.get(i).reverse()))) {
                back.apply(workspace);
                applyToShadow(back, shadow);
                if (!edgeLanded(back, workspace)) {
                    FeatureOperation f = (FeatureOperation) back;
                    missed.putIfAbsent(f.modelElementId().value() + "\u0000" + f.featureName(), f);
                }
            }
        }
        for (FeatureOperation edge : missed.values()) {
            restoreFromShadow(edge, workspace, shadow);
        }
    }

    /**
     * A neutral copy of every element the batch takes an edge to a deleted element from — the elements whose edges a
     * live rewind can miss. Undone alongside the workspace, it says exactly what each such feature held before the
     * batch, positions included, which neither the reversal's own position nor its own value can: the operations
     * undone after it may shift the list it named, or take back an edge the batch itself had added. Empty, and free,
     * for a batch that deletes nothing.
     */
    private static InMemoryProject shadowOfEdgesToDeletedTargets(List<AbstractOperation> local, Project ws) {
        InMemoryProject shadow = new InMemoryProject();
        Set<ModelElementId> gone = DanglingEdges.deletedBy(local);
        if (gone.isEmpty()) {
            return shadow;
        }
        for (AbstractOperation op : flatten(local)) {
            if (op instanceof FeatureOperation f && takesAnEdgeTo(op, gone)) {
                ModelElementId owner = f.modelElementId();
                if (!shadow.contains(owner) && ws.element(owner) != null) {
                    shadow.addElement(ws.element(owner).deepCopy());
                }
            }
        }
        return shadow;
    }

    /** Whether {@code op} removes an edge naming one of {@code gone}: what a reversal then has to put back. */
    private static boolean takesAnEdgeTo(AbstractOperation op, Set<ModelElementId> gone) {
        if (op instanceof MReferenceMoveOperation) {
            return false;
        }
        if (op instanceof MultiReferenceOperation m) {
            return !m.isAdd() && !Collections.disjoint(m.values(), gone);
        }
        if (op instanceof SingleReferenceOperation s) {
            return s.oldValue() != null && gone.contains(s.oldValue());
        }
        if (op instanceof MapOperation m) {
            return m.oldValue() != null && m.oldValue().reference() != null && gone.contains(m.oldValue().reference());
        }
        if (op instanceof FeatureMapOperation fm) {
            return !fm.isAdd() && fm.entry().value().reference() != null
                    && gone.contains(fm.entry().value().reference());
        }
        return false;
    }

    /** Applies an edge edit of a shadowed element to the shadow; nothing else changes a shadowed feature. */
    private static void applyToShadow(AbstractOperation op, InMemoryProject shadow) {
        if (op instanceof FeatureOperation f && shadow.contains(f.modelElementId())
                && (op instanceof MultiReferenceOperation || op instanceof SingleReferenceOperation
                    || op instanceof MapOperation || op instanceof FeatureMapOperation
                    || op instanceof FeatureMapMoveOperation)) {
            op.apply(shadow);
        }
    }

    private static List<AbstractOperation> flatten(List<AbstractOperation> ops) {
        List<AbstractOperation> out = new ArrayList<>();
        for (AbstractOperation op : ops) {
            if (op instanceof CompositeOperation c) {
                out.addAll(flatten(c.subOperations()));
            } else {
                out.add(op);
            }
        }
        return out;
    }

    /**
     * Puts back what the shadow says the missed edge's feature held and the workspace could not: list entries at the
     * shadow's positions, front to back, so the list becomes the shadow's; a single reference or a map cell as the
     * shadow has it. Where the shadow has not got the element — a miss nothing anticipated — nothing is restored,
     * which is what the rewind did before it restored anything.
     */
    private static void restoreFromShadow(FeatureOperation missed, Project ws, InMemoryProject shadow) {
        ModelElementId owner = missed.modelElementId();
        String feature = missed.featureName();
        ModelElement live = ws.element(owner);
        ModelElement want = shadow.element(owner);
        if (live == null || want == null) {
            return;
        }
        if (missed instanceof SingleReferenceOperation s) {
            List<ModelElementId> target = want.references(feature);
            List<ModelElementId> now = live.references(feature);
            if (!target.equals(now)) {
                new SingleReferenceOperation(owner, feature, s.bidirectional(), s.oppositeFeature(),
                        now.isEmpty() ? null : now.get(0), target.isEmpty() ? null : target.get(0)).apply(ws);
            }
        } else if (missed instanceof MultiReferenceOperation m) {
            List<ModelElementId> target = want.references(feature);
            for (int i = 0; i < target.size(); i++) {
                List<ModelElementId> now = live.references(feature);
                if (!now.contains(target.get(i))) {
                    new MultiReferenceOperation(owner, feature, m.bidirectional(), m.oppositeFeature(), true,
                            Math.min(i, now.size()), List.of(target.get(i))).apply(ws);
                }
            }
        } else if (missed instanceof MapOperation) {
            for (Map.Entry<Object, MapValue> cell : want.mapValues(feature).entrySet()) {
                MapValue now = live.mapValues(feature).get(cell.getKey());
                if (cell.getValue().reference() != null && !cell.getValue().equals(now)) {
                    new MapOperation(owner, feature, cell.getKey(), now, cell.getValue()).apply(ws);
                }
            }
        } else if (missed instanceof FeatureMapOperation fm) {
            List<FeatureMapEntry> target = want.featureMap(feature);
            for (int i = 0; i < target.size(); i++) {
                List<FeatureMapEntry> now = live.featureMap(feature);
                if ((i >= now.size() || !now.get(i).equals(target.get(i)))
                        && countOf(now, target.get(i)) < countOf(target.subList(0, i + 1), target.get(i))) {
                    new FeatureMapOperation(owner, feature, true, Math.min(i, now.size()), target.get(i), fm.unique())
                            .apply(ws);
                }
            }
        }
    }

    private static int countOf(List<FeatureMapEntry> entries, FeatureMapEntry entry) {
        int n = 0;
        for (FeatureMapEntry e : entries) {
            if (e.equals(entry)) {
                n++;
            }
        }
        return n;
    }

    /** Whether an operation that writes an edge left it in place; {@code true} for anything that writes none. */
    private static boolean edgeLanded(AbstractOperation op, Project ws) {
        if (!(op instanceof FeatureOperation f) || op instanceof MReferenceMoveOperation) {
            return true;
        }
        ModelElement owner = ws.element(f.modelElementId());
        if (owner == null) {
            return true; // nothing to hold the edge; not this method's case
        }
        String feature = f.featureName();
        if (op instanceof SingleReferenceOperation s) {
            return s.newValue() == null || owner.references(feature).contains(s.newValue());
        }
        if (op instanceof MultiReferenceOperation m) {
            return !m.isAdd() || owner.references(feature).containsAll(m.values());
        }
        if (op instanceof MapOperation m) {
            return m.newValue() == null || m.newValue().reference() == null
                    || Objects.equals(owner.mapValues(feature).get(m.key()), m.newValue());
        }
        if (op instanceof FeatureMapOperation fm) {
            return !fm.isAdd() || fm.entry().value().reference() == null
                    || owner.featureMap(feature).contains(fm.entry());
        }
        return true;
    }


    /**
     * <b>A rejected end of a bidirectional edit takes the other ends of that edit with it</b>, so head never keeps half
     * a pair.
     *
     * <p>The recorder writes one edit to an {@code eOpposite} pair as an operation per end that moved, and the detector
     * grades each on its own slot. When the incoming side wins one of them, the others used to stay: the replica set
     * {@code p0.left = p3}, the other user had made {@code p3.right = p4}, prefer-incoming rejected the local
     * {@code p3.right = p0} and kept the local {@code p0.left = p3}, and head held {@code p0.left = p3} against
     * {@code p3.right = p4} (design ledger, 2026-12-09). Two local operations are ends of one edit when each names the
     * other's element as a value and one writes the other's opposite feature; the closure runs to a fixpoint because an
     * edit that takes a target from a previous partner has three ends, joined in a chain.
     *
     * <p>Only top-level reference operations are joined. A composite or a move is left to the rules it had: a move
     * changes no opposite end, and a composite is the recorder's undo, which carries its own pairs.
     */
    private static void closeRejectionOverPairs(Set<AbstractOperation> rejected, List<AbstractOperation> local) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (AbstractOperation op : local) {
                if (rejected.contains(op) || !isPairEnd(op)) {
                    continue;
                }
                for (AbstractOperation r : new ArrayList<>(rejected)) {
                    if (isPairEnd(r) && endsOfOneEdit((ReferenceOperation) op, (ReferenceOperation) r)) {
                        rejected.add(op);
                        changed = true;
                        break;
                    }
                }
            }
        }
    }

    private static boolean isPairEnd(AbstractOperation op) {
        return op instanceof ReferenceOperation ref && ref.bidirectional() && ref.oppositeFeature() != null
                && !(op instanceof MReferenceMoveOperation);
    }

    private static boolean endsOfOneEdit(ReferenceOperation a, ReferenceOperation b) {
        boolean opposite = b.featureName().equals(a.oppositeFeature()) || a.featureName().equals(b.oppositeFeature());
        return opposite && valuesOf(a).contains(b.modelElementId()) && valuesOf(b).contains(a.modelElementId());
    }

    /** The elements a reference operation names as values: both sides of a set, or the values a list edit moves. */
    private static Set<ModelElementId> valuesOf(ReferenceOperation op) {
        Set<ModelElementId> values = new LinkedHashSet<>();
        if (op instanceof SingleReferenceOperation s) {
            if (s.oldValue() != null) {
                values.add(s.oldValue());
            }
            if (s.newValue() != null) {
                values.add(s.newValue());
            }
        } else if (op instanceof MultiReferenceOperation m) {
            values.addAll(m.values());
        }
        return values;
    }

    /**
     * <b>When a kept local set overwrites what the incoming side put in a bidirectional single slot, the incoming
     * partner is released from its end too</b>; {@code null} when there is nothing to release.
     *
     * <p>The local side wins {@code p3.right}, which the incoming side had set to {@code p4} along with
     * {@code p4.left = p3}. The value need not be the incoming side's: when an earlier local edit that took this slot's
     * partner away is rejected, a later edit recorded against its result finds the base's partner still there
     * (design ledger, 2026-12-09: {@code p5.left} recorded as {@code null → p2} after a rejected take, re-applied as
     * {@code p0 → p2}). Re-applying {@code p3.right = p0} on the neutral model writes that slot only, so head used
     * to keep {@code p4.left = p3} with {@code p3.right = p0}: half a pair, and a live replica, whose model writes both
     * ends, disagreed with it (design ledger, 2026-12-09). The local batch cannot carry that release, because the
     * partner did not exist when the user made the edit; the merge adds it.
     *
     * <p>Asked of the re-recorded set, whose old value is what head holds in the slot: a value the user never saw
     * there and the set does not write. Not of the slot itself, because on a live model an earlier operation of the
     * same edit may already have written it — {@code p0.mentees.add(p1)} sets {@code p1.mentor} as it goes, and the
     * overwritten mentor survives only as that operation's echo. Whether the partner's end is single or a list is read
     * off any operation on that feature in either side's batch; if none writes it, nothing is released, because
     * nothing says which it is.
     * The release goes through the same re-apply as everything else, so on a live model, which has already cleared the
     * end itself, it is kept as an echo with the value head still holds, and dropped if nothing explains it.
     */
    private static AbstractOperation releaseOfAnOverwrittenPartner(AbstractOperation recorded,
                                                                   AbstractOperation applied, Project ws,
                                                                   List<AbstractOperation> incomingApply,
                                                                   List<AbstractOperation> local) {
        if (!(recorded instanceof SingleReferenceOperation s) || !(applied instanceof SingleReferenceOperation r)
                || !r.bidirectional() || r.oppositeFeature() == null) {
            return null;
        }
        ModelElementId held = r.oldValue();
        if (held == null || held.equals(s.oldValue()) || held.equals(r.newValue())) {
            return null;
        }
        ModelElement partner = ws.element(held);
        ReferenceOperation writer = writerOf(incomingApply, r.oppositeFeature());
        if (writer == null) {
            writer = writerOf(local, r.oppositeFeature());
        }
        if (partner == null || writer == null) {
            return null;
        }
        List<ModelElementId> far = partner.references(r.oppositeFeature());
        if (writer instanceof SingleReferenceOperation) {
            if (!far.isEmpty() && !far.get(0).equals(r.modelElementId())) {
                return null; // the partner has moved on already; its end is not ours to clear
            }
            return new SingleReferenceOperation(held, r.oppositeFeature(), true, r.featureName(),
                    r.modelElementId(), null);
        }
        return new MultiReferenceOperation(held, r.oppositeFeature(), true, r.featureName(), false,
                Math.max(far.indexOf(r.modelElementId()), 0), List.of(r.modelElementId()));
    }

    /**
     * A reference operation in {@code span}, composites included, that writes {@code feature} of any element — enough to
     * say whether that feature is single or a list, which is all the release needs and the neutral model cannot say.
     */
    private static ReferenceOperation writerOf(List<AbstractOperation> span, String feature) {
        for (AbstractOperation op : span) {
            ReferenceOperation found = op instanceof CompositeOperation c ? writerOf(c.subOperations(), feature)
                    : op instanceof ReferenceOperation r && r.featureName().equals(feature)
                            && !(op instanceof MReferenceMoveOperation) ? r : null;
            if (found != null) {
                return found;
            }
        }
        return null;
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
