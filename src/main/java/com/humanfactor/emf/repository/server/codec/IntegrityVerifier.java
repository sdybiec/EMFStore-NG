package com.humanfactor.emf.repository.server.codec;

import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;

/**
 * Scans a {@link PersistenceProvider} and verifies each project's version graph is well-formed
 * (production-readiness PROD-05): exactly one root, every parent link resolves, sequences are unique, the
 * child ({@code next}) links are consistent, and every branch head points at a stored version. The
 * append-only model makes this cheap — nothing to reconcile, only continuity to confirm — and it is the tool
 * an operator runs after a restore, or on a schedule, to catch silent corruption.
 *
 * <p>{@link #checkChain} is the shared per-project check, reused by {@link StoreBackup#verify} so a store and
 * a backup archive are judged by the same rules.
 */
public final class IntegrityVerifier {

    /** One integrity failure: which project, and what is wrong. */
    public record Problem(String projectId, String detail) {
    }

    /** The outcome of a scan: the problems found, {@link #ok()} iff none. */
    public record Report(List<Problem> problems) {
        public boolean ok() {
            return problems.isEmpty();
        }
    }

    private final PersistenceProvider store;

    public IntegrityVerifier(PersistenceProvider store) {
        this.store = store;
    }

    /** Scans every project in the store and returns all integrity problems (empty ⇒ sound). */
    public Report verify() {
        List<Problem> problems = new ArrayList<>();
        for (String projectId : store.projectIds()) {
            List<Version> versions = store.versions(projectId);
            problems.addAll(checkChain(projectId, versions));
            problems.addAll(checkBranches(projectId, versions));
        }
        return new Report(List.copyOf(problems));
    }

    /**
     * Verifies a single project's version set: exactly one root (no predecessor), no duplicate sequences,
     * every {@code previous()}/{@code mergedFrom()} pointer resolves within the set, and every {@code next()}
     * child exists. Static and store-free so both the live scan and the archive verifier share one rule set.
     */
    public static List<Problem> checkChain(String projectId, List<Version> versions) {
        List<Problem> problems = new ArrayList<>();
        Map<VersionId, Version> byId = new HashMap<>();
        Set<Integer> sequences = new HashSet<>();
        int roots = 0;

        for (Version v : versions) {
            if (byId.put(v.id(), v) != null) {
                problems.add(new Problem(projectId, "duplicate version id: " + v.id().value()));
            }
            if (!sequences.add(v.sequence())) {
                problems.add(new Problem(projectId, "duplicate sequence " + v.sequence()
                        + " at version " + v.id().value()));
            }
        }

        for (Version v : versions) {
            // A version with a snapshot is self-contained: resolve stops there and never follows its
            // previous(), so a re-baseline anchor whose predecessor was pruned (PROD-09) is a valid root,
            // not corruption. Only a NON-snapshot version needs its previous() to resolve.
            boolean predecessorPresent = v.previous() != null && byId.containsKey(v.previous());
            if (v.previous() == null || (!predecessorPresent && v.hasSnapshot())) {
                roots++;
            } else if (!predecessorPresent) {
                problems.add(new Problem(projectId, "version " + v.id().value()
                        + " has a dangling previous: " + v.previous().value()));
            }
            if (v.mergedFrom() != null && !byId.containsKey(v.mergedFrom())) {
                problems.add(new Problem(projectId, "version " + v.id().value()
                        + " has a dangling merge parent: " + v.mergedFrom().value()));
            }
            for (VersionId child : v.next()) {
                if (!byId.containsKey(child)) {
                    problems.add(new Problem(projectId, "version " + v.id().value()
                            + " links a missing child: " + child.value()));
                }
            }
        }
        if (roots != 1) {
            problems.add(new Problem(projectId, "expected exactly one root version, found " + roots));
        }
        return problems;
    }

    private List<Problem> checkBranches(String projectId, List<Version> versions) {
        List<Problem> problems = new ArrayList<>();
        Set<VersionId> ids = new HashSet<>();
        for (Version v : versions) {
            ids.add(v.id());
        }
        for (Branch b : store.branches(projectId)) {
            if (!ids.contains(b.head())) {
                problems.add(new Problem(projectId, "branch '" + b.name() + "' head points at a missing version: "
                        + b.head().value()));
            }
        }
        return problems;
    }
}
