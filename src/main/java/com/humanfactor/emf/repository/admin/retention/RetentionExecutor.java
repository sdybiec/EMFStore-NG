package com.humanfactor.emf.repository.admin.retention;

import com.humanfactor.emf.repository.admin.audit.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Executes history retention safely (production-readiness PROD-09): the counterpart to the "identify" half
 * (a {@link RetentionPolicy} selecting candidates). It <b>archives then deletes</b> pruned versions and
 * cleans up orphan rows, and — the safety invariant — it <b>never removes a version required to
 * {@code resolve} any branch head</b>.
 *
 * <p>Correctness rests on the resolve model: {@code resolve(target)} walks back to the nearest ancestor
 * <i>snapshot</i> and replays forward, never following that snapshot's predecessor. So the versions a head
 * needs are exactly {its nearest snapshot} ∪ {the path from there to the head}. Everything older than a
 * head's anchoring snapshot is prunable — a re-baseline — because no resolve will ever replay it. That
 * snapshot then reads as a self-contained root (see {@code IntegrityVerifier}: a snapshot version with an
 * absent predecessor is a valid re-baseline anchor, not corruption).
 *
 * <p>Two kinds of removal:
 * <ul>
 *   <li><b>Retention prune</b> — policy candidates that are reachable history but not required to resolve any
 *       head (and not a head or a referenced merge parent).</li>
 *   <li><b>Orphan GC</b> — versions reachable from no branch head at all: the debris of an
 *       insert-before-advance crash (a version appended, but the branch head never advanced to it).</li>
 * </ul>
 * Every removal is archived to the {@link ArchiveSink} and recorded in the {@link AuditLog}.
 */
public final class RetentionExecutor {

    /** What one execution did. */
    public record Report(List<VersionId> pruned, List<VersionId> orphansCollected, List<VersionId> skippedUnsafe) {
        public int total() {
            return pruned.size() + orphansCollected.size();
        }
    }

    private final PersistenceProvider store;
    private final ArchiveSink archive;
    private final AuditLog audit;
    private com.humanfactor.emf.repository.governance.LegalHoldRegistry legalHold; // null ⇒ no holds consulted

    public RetentionExecutor(PersistenceProvider store, ArchiveSink archive, AuditLog audit) {
        this.store = store;
        this.archive = archive;
        this.audit = audit;
    }

    /**
     * Makes retention respect legal holds (production-readiness PROD-16): a project id held in {@code registry}
     * is never pruned or GC'd — legal hold overrides retention. Supply the same registry the tenant lifecycle
     * and WORM audit log use, so "on hold" means the same thing everywhere.
     */
    public RetentionExecutor withLegalHolds(com.humanfactor.emf.repository.governance.LegalHoldRegistry registry) {
        this.legalHold = registry;
        return this;
    }

    /**
     * Applies {@code policy} to {@code branch} of {@code projectId} and executes the safe subset, then GCs
     * orphans across the whole project. Returns what was pruned, GC'd, and skipped-as-unsafe.
     */
    public Report execute(String projectId, String branchName, RetentionPolicy policy) {
        if (legalHold != null && legalHold.isHeld(projectId)) {
            audit.record(new AuditEvent("retention", 0L, "retention-skipped-legal-hold", projectId, ""));
            return new Report(List.of(), List.of(), List.of()); // legal hold overrides retention
        }
        Map<VersionId, Version> all = indexVersions(projectId);
        Set<VersionId> reachable = reachableFromAllHeads(projectId, all);
        Set<VersionId> requiredToResolve = requiredToResolveAllHeads(projectId, all);
        Set<VersionId> mergeParents = referencedMergeParents(all, reachable);
        Set<VersionId> heads = branchHeadIds(projectId);

        // --- Retention prune: policy candidates on this branch, minus anything still needed ---
        List<Version> history = historyOf(projectId, branchName, all); // oldest first
        List<VersionId> candidates = policy.selectForPruning(history);
        List<VersionId> pruned = new ArrayList<>();
        List<VersionId> skipped = new ArrayList<>();
        for (VersionId id : candidates) {
            boolean safe = reachable.contains(id)          // real history (not already orphan)
                    && !requiredToResolve.contains(id)     // not needed to resolve any head
                    && !mergeParents.contains(id)          // not a retained version's merge parent
                    && !heads.contains(id);                // never a branch head
            if (safe) {
                archiveAndRemove(projectId, all.get(id), "retention-prune");
                pruned.add(id);
            } else {
                skipped.add(id);
            }
        }

        // --- Orphan GC on the POST-prune graph: catches versions the prune just stranded (e.g. an old root
        //     left disconnected once the middle history is re-baselined) as well as insert-before-advance
        //     crash debris. Re-index because the prune above mutated the store. ---
        List<VersionId> orphans = removeUnreachable(projectId);

        audit.record(new AuditEvent("retention", 0L, "retention-execute", projectId,
                "branch=" + branchName + " pruned=" + pruned.size()
                        + " orphans=" + orphans.size() + " skipped=" + skipped.size()));
        return new Report(pruned, orphans, skipped);
    }

    /** Orphan GC only (no policy): removes versions reachable from no branch head. */
    public Report collectOrphans(String projectId) {
        List<VersionId> orphans = removeUnreachable(projectId);
        audit.record(new AuditEvent("retention", 0L, "orphan-gc", projectId, "orphans=" + orphans.size()));
        return new Report(List.of(), orphans, List.of());
    }

    // ---- internals -------------------------------------------------------------

    /** Removes every version reachable from no branch head, archiving and auditing each. */
    private List<VersionId> removeUnreachable(String projectId) {
        Map<VersionId, Version> all = indexVersions(projectId);
        Set<VersionId> reachable = reachableFromAllHeads(projectId, all);
        List<VersionId> removed = new ArrayList<>();
        for (Version v : all.values()) {
            if (!reachable.contains(v.id())) {
                archiveAndRemove(projectId, v, "orphan-gc");
                removed.add(v.id());
            }
        }
        return removed;
    }

    private void archiveAndRemove(String projectId, Version v, String reason) {
        archive.archive(projectId, v);                 // cold storage first — a prune is never a pure loss
        store.remove(projectId, v.id());
        audit.record(new AuditEvent("retention", 0L, reason, projectId,
                "version=" + v.id().value() + " seq=" + v.sequence()));
    }

    private Map<VersionId, Version> indexVersions(String projectId) {
        Map<VersionId, Version> byId = new HashMap<>();
        for (Version v : store.versions(projectId)) {
            byId.put(v.id(), v);
        }
        return byId;
    }

    private Set<VersionId> branchHeadIds(String projectId) {
        Set<VersionId> heads = new HashSet<>();
        for (Branch b : store.branches(projectId)) {
            heads.add(b.head());
        }
        return heads;
    }

    /** Every version reachable from any branch head via {@code previous()} and {@code mergedFrom()}. */
    private Set<VersionId> reachableFromAllHeads(String projectId, Map<VersionId, Version> all) {
        Set<VersionId> reachable = new HashSet<>();
        Deque<VersionId> stack = new ArrayDeque<>(branchHeadIds(projectId));
        while (!stack.isEmpty()) {
            VersionId id = stack.pop();
            Version v = all.get(id);
            if (v == null || !reachable.add(id)) {
                continue;
            }
            if (v.previous() != null) {
                stack.push(v.previous());
            }
            if (v.mergedFrom() != null) {
                stack.push(v.mergedFrom());
            }
        }
        return reachable;
    }

    /**
     * The versions required to {@code resolve} every branch head: for each head, walk {@code previous()} until
     * (and including) the first version carrying a snapshot — resolve never goes past it.
     */
    private Set<VersionId> requiredToResolveAllHeads(String projectId, Map<VersionId, Version> all) {
        Set<VersionId> required = new HashSet<>();
        for (VersionId head : branchHeadIds(projectId)) {
            VersionId cursor = head;
            while (cursor != null) {
                Version v = all.get(cursor);
                if (v == null || !required.add(cursor)) {
                    break; // absent, or already walked this tail
                }
                if (v.hasSnapshot()) {
                    break; // resolve stops here — nothing older is needed for this head
                }
                cursor = v.previous();
            }
        }
        return required;
    }

    /** Merge parents referenced by any reachable version — kept so a retained merge never dangles. */
    private Set<VersionId> referencedMergeParents(Map<VersionId, Version> all, Set<VersionId> reachable) {
        Set<VersionId> parents = new HashSet<>();
        for (VersionId id : reachable) {
            Version v = all.get(id);
            if (v != null && v.mergedFrom() != null) {
                parents.add(v.mergedFrom());
            }
        }
        return parents;
    }

    private List<Version> historyOf(String projectId, String branchName, Map<VersionId, Version> all) {
        Branch branch = store.branch(projectId, branchName);
        if (branch == null) {
            return List.of();
        }
        List<Version> chain = new ArrayList<>();
        VersionId cursor = branch.head();
        while (cursor != null) {
            Version v = all.get(cursor);
            if (v == null) {
                break;
            }
            chain.add(v);
            cursor = v.previous();
        }
        java.util.Collections.reverse(chain); // oldest first, matching RetentionPolicy's contract
        return chain;
    }
}
