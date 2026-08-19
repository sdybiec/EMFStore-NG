package com.humanfactor.emf.repository.merge;

import com.humanfactor.emf.repository.conflict.Conflict;
import com.humanfactor.emf.repository.conflict.ConflictDetector;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
        ConflictResult conflicts = detector.detect(incoming, local);
        List<Decision> decisions = buildDecisions(conflicts, local, localCommitTime, incomingCommitTime);

        // Phase 1: resolve decisions (may abort without touching the workspace).
        Set<AbstractOperation> rejected = identitySet();
        List<AbstractOperation> synthesized = new ArrayList<>();
        try {
            for (Decision decision : decisions) {
                MergeResolution resolution = policy.resolve(decision);
                if (resolution.choice() == MergeChoice.ACCEPT_INCOMING) {
                    rejected.addAll(decision.localOperations());
                }
                synthesized.addAll(resolution.synthesizedOperations()); // Tier C: applied on top of the incoming base
            }
        } catch (MergeAbortedException aborted) {
            return MergeResult.aborted(decisions);
        }
        closeRejectionUnderRequires(rejected, local);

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
        for (AbstractOperation op : incomingApply) {
            op.apply(workspace);
        }
        for (AbstractOperation op : kept) {
            op.apply(workspace);
        }
        for (AbstractOperation op : synthesized) {
            op.apply(workspace);
        }

        // The new pending list is the kept local delta plus the synthesized merge operations.
        List<AbstractOperation> mergedPending = new ArrayList<>(kept);
        mergedPending.addAll(synthesized);
        return MergeResult.merged(decisions, mergedPending);
    }

    /** Groups hard conflicts into decisions (connected components of the conflict graph), stamped with commit times. */
    private List<Decision> buildDecisions(ConflictResult conflicts, List<AbstractOperation> local,
                                          Instant localCommitTime, Instant incomingCommitTime) {
        Set<AbstractOperation> localSet = identitySet();
        localSet.addAll(local);

        Map<AbstractOperation, List<AbstractOperation>> adjacency = new IdentityHashMap<>();
        List<Conflict> hard = conflicts.conflicts().stream()
                .filter(c -> c.severity() == Severity.HARD).toList();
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
    private void closeRejectionUnderRequires(Set<AbstractOperation> rejected, List<AbstractOperation> local) {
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

    private static Set<AbstractOperation> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }
}
