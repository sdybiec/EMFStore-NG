package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.api.AlreadyExistsException;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.drift.HistoryChain;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.server.snapshot.ConfigurableSnapshotPolicy;
import com.humanfactor.emf.repository.server.snapshot.SnapshotPolicy;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Owns the version tree (spec §6.2): appends change packages, creates branches, and
 * materializes any version from the nearest ancestor snapshot plus replayed change
 * packages. Snapshot spacing (v0, every N versions, and at branch points) bounds
 * resolve cost.
 *
 * <p>This is the low-level engine. The optimistic {@code commit}/{@code update}/
 * {@code sync} protocols (spec §7) are layered on top in Phase 3.
 *
 * <p><b>Concurrency.</b> A <b>per-project</b> {@link ReadWriteLock} gives concurrent clients <b>snapshot-isolated</b>
 * reads: a mutation of project&nbsp;P ({@code commit}/{@code share}/…) holds P's write lock while it appends, and a read
 * of P ({@code resolve}/{@code getChanges}/{@code history}/…) holds P's read lock for its whole ancestor-chain walk, so
 * a reader never observes a half-applied append. Without this, a client's rebase reads (its {@code getChanges} chasing
 * {@code previous} links across several provider calls) could interleave a concurrent commit and see a torn snapshot —
 * the in-process cause of the torture harness's finding&nbsp;#5. The lock is <b>per project</b> so work on different
 * projects runs fully in parallel (only same-project read-vs-write is ordered); the shared project registry the
 * per-project locks don't cover is made safe in {@code InMemoryPersistenceProvider} (a synchronized, still-ordered
 * map). Many readers share a project's read lock; each lock is reentrant and every internal cross-call is same-project
 * read-within-read or read-within-write (a mutation's snapshot materialization calls {@code resolve}), never a
 * read-to-write upgrade, and no method spans two projects, so it cannot deadlock. Commits are also serialized per
 * project by the {@code CommitCoordinator} above this engine; this lock is orthogonal — it orders reads against writes.
 */
public final class VersioningEngine {

    private final PersistenceProvider provider;
    private final SnapshotPolicy snapshotPolicy;
    private final ConcurrentHashMap<String, ReadWriteLock> projectLocks = new ConcurrentHashMap<>();
    private com.humanfactor.emf.repository.observability.PerformanceMetrics metrics; // optional (spec §13.3)

    public VersioningEngine(PersistenceProvider provider) {
        this(provider, 5);
    }

    /** Attaches the performance-metrics collector so {@code resolve} records replay depth (spec §13.3). */
    public VersioningEngine withMetrics(com.humanfactor.emf.repository.observability.PerformanceMetrics metrics) {
        this.metrics = metrics;
        return this;
    }

    public VersioningEngine(PersistenceProvider provider, int snapshotInterval) {
        this(provider, SnapshotPolicy.fixed(snapshotInterval));
    }

    /**
     * Uses a {@link SnapshotPolicy} to decide the snapshot interval per project (spec §6.2). Supply a
     * {@link ConfigurableSnapshotPolicy} to allow per-project overrides an operator can change at runtime;
     * the default is one fixed interval for every project.
     */
    public VersioningEngine(PersistenceProvider provider, SnapshotPolicy snapshotPolicy) {
        this.provider = provider;
        this.snapshotPolicy = snapshotPolicy;
    }

    /** The backing store — used by the service to persist per-project metadata (e.g. the metamodel id, ADR 0008). */
    public PersistenceProvider provider() {
        return provider;
    }

    /** This project's read/write lock, created on first use. */
    private ReadWriteLock lockFor(String projectId) {
        return projectLocks.computeIfAbsent(projectId, k -> new ReentrantReadWriteLock());
    }

    /** Runs a read of {@code projectId} under its read lock (shared with other readers, excluded by a mutation of it). */
    private <T> T read(String projectId, Supplier<T> body) {
        ReadWriteLock lock = lockFor(projectId);
        lock.readLock().lock();
        try {
            return body.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** Runs a mutation of {@code projectId} under its write lock (exclusive of that project's readers and mutations). */
    private <T> T write(String projectId, Supplier<T> body) {
        ReadWriteLock lock = lockFor(projectId);
        lock.writeLock().lock();
        try {
            return body.get();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Shares a project: creates its history with v0 (always snapshotted). */
    public Version share(String projectId, Project initial, LogMessage log) {
        return write(projectId, () -> {
            if (provider.hasProject(projectId)) {
                throw AlreadyExistsException.project(projectId);
            }
            VersionId id = VersionId.of("v0");
            // The root's chain is EMPTY folded with an empty package — i.e. EMPTY itself. Stated rather than
            // left implicit: a client checking out the root and folding nothing must reach the same value, and
            // that only holds if the root is seeded from the named constant rather than from null.
            Version root = new Version(id, Branch.DEFAULT, 0, null, null,
                    new ChangePackage(List.of(), log), Snapshot.of(initial, ProjectDigest.of(initial)),
                    HistoryChain.EMPTY);
            provider.createProject(projectId, root);
            return root;
        });
    }

    /** Commits a change package to the head of the default branch. */
    public Version commit(String projectId, ChangePackage changePackage, LogMessage log) {
        return commit(projectId, Branch.DEFAULT, changePackage, log);
    }

    /** Commits a change package to the head of the named branch, advancing it. */
    public Version commit(String projectId, String branchName, ChangePackage changePackage, LogMessage log) {
        return write(projectId, () -> {
            Branch branch = requireBranch(projectId, branchName);
            Version base = provider.version(projectId, branch.head());
            return append(projectId, branch, base, changePackage, log);
        });
    }

    /** Creates a new branch whose head starts at an existing version (the branch point). */
    public Branch createBranch(String projectId, VersionId fromVersion, String newBranchName) {
        return write(projectId, () -> {
            provider.version(projectId, fromVersion); // validate
            if (provider.branch(projectId, newBranchName) != null) {
                throw AlreadyExistsException.branch(projectId, newBranchName);
            }
            Branch branch = new Branch(newBranchName, fromVersion);
            provider.addBranch(projectId, branch);
            return branch;
        });
    }

    /**
     * Records a <b>merge commit</b> onto {@code branchName}: a new version whose {@code previous} is the branch head
     * and whose {@code mergedFrom} is {@code mergedFromVersion} (the tip of the branch being merged in). This is the
     * only path that mints a version with a second parent, so it is what puts a cross-branch merge edge into the
     * version graph. The change package is the merge result applied to the target branch.
     */
    public Version commitMerge(String projectId, String branchName, VersionId mergedFromVersion,
                               ChangePackage changePackage, LogMessage log) {
        return write(projectId, () -> {
            Branch branch = requireBranch(projectId, branchName);
            Version base = provider.version(projectId, branch.head());
            provider.version(projectId, mergedFromVersion); // validate the merged-in version exists
            return append(projectId, branch, base, mergedFromVersion, changePackage, log);
        });
    }

    private Version append(String projectId, Branch branch, Version base,
                           ChangePackage changePackage, LogMessage log) {
        return append(projectId, branch, base, null, changePackage, log);
    }

    private Version append(String projectId, Branch branch, Version base, VersionId mergedFrom,
                           ChangePackage changePackage, LogMessage log) {
        int seq = provider.versionCount(projectId);
        VersionId id = VersionId.of("v" + seq);

        // Snapshot at spaced intervals and at branch points (first commit onto a branch). The interval is
        // per-project (a runtime override or the global default), consulted here on the commit path.
        boolean branchPoint = !base.branch().equals(branch.name());
        boolean snapshotHere = branchPoint || seq % snapshotPolicy.intervalFor(projectId) == 0;

        Snapshot snapshot = null;
        if (snapshotHere) {
            Project state = resolve(projectId, base.id());
            changePackage.apply(state);
            // Option B: the state is already materialised here, so the digest adds no materialisation.
            //
            // It does not follow — and this comment used to say — that the digest "costs only the hash". Measured
            // (CommitPathDigestBenchmarkTest), the hash is under a third of it; the rest is building the canonical
            // form *from* the materialised state, which having the model in hand does not pay for. On the real
            // dataset that is ~170 ms of a ~239 ms digest. Having the state is one of three phases, not two.
            snapshot = Snapshot.of(state, ProjectDigest.of(state));
        }

        // Option D: fold this package's operations onto the chain the parent carried. O(the package) — no
        // resolve, no materialisation — which is why this can sit on the commit path where a state digest
        // could not. The chain follows `previous`, the ancestry a client replays; a merge's second parent is
        // reached through this version's own package, which is what the client receives and folds.
        String historyChain = HistoryChain.fold(base.historyChain(), changePackage.operations());

        Version version = new Version(id, branch.name(), seq, base.id(), mergedFrom,
                changePackage, snapshot, historyChain);
        provider.append(projectId, version);
        provider.setBranchHead(projectId, branch.name(), id);
        return version;
    }

    /**
     * Re-materializes a full project history <b>verbatim</b> from an export bundle (spec §13.4; history import): the
     * versions keep their original ids, sequences, {@code previous}/{@code mergedFrom} links, change packages, and
     * snapshots. Unlike {@code commit}/{@code share}, nothing is re-minted or re-snapshotted. The project must not
     * already exist. Versions are inserted in sequence order so each one's parent is present before it is appended
     * (the store rebuilds the {@code next} links); the branch heads and metamodel id are then restored.
     */
    public void importHistory(String projectId, List<Version> versions, List<Branch> branches, String metamodelId) {
        write(projectId, () -> {
            if (provider.hasProject(projectId)) {
                throw AlreadyExistsException.project(projectId);
            }
            if (versions.isEmpty()) {
                throw new IllegalArgumentException("cannot import an empty history into " + projectId);
            }
            List<Version> ordered = new ArrayList<>(versions);
            ordered.sort(java.util.Comparator.comparingInt(Version::sequence));
            Version root = ordered.stream().filter(v -> v.previous() == null).findFirst().orElseThrow(
                    () -> new IllegalArgumentException("history for " + projectId + " has no root version (previous=null)"));

            provider.createProject(projectId, root); // seeds the store with the root and the default branch at it
            for (Version version : ordered) {
                if (!version.id().equals(root.id())) {
                    provider.append(projectId, version);
                }
            }
            for (Branch branch : branches) {
                if (provider.branch(projectId, branch.name()) == null) {
                    provider.addBranch(projectId, new Branch(branch.name(), branch.head()));
                } else {
                    provider.setBranchHead(projectId, branch.name(), branch.head());
                }
            }
            if (metamodelId != null) {
                provider.setMetamodel(projectId, metamodelId);
            }
            return null;
        });
    }

    /**
     * Materializes the project state at a version: starts from the nearest ancestor
     * snapshot and replays the intervening change packages forward (spec §6.2).
     */
    public Project resolve(String projectId, VersionId versionId) {
        return read(projectId, () -> {
            Version target = provider.version(projectId, versionId);
            List<Version> replay = new ArrayList<>();
            Version cursor = target;
            while (!cursor.hasSnapshot()) {
                replay.add(cursor);
                cursor = provider.version(projectId, cursor.previous());
            }
            Project state = cursor.snapshot().state();
            if (metrics != null) {
                metrics.recordResolveReplayDepth(replay.size()); // replay cost for snapshot-interval tuning (§13.3)
            }
            Collections.reverse(replay); // from just-after-snapshot ... target
            for (Version v : replay) {
                v.changePackage().apply(state);
            }
            return state;
        });
    }

    /**
     * The operations transforming {@code from} into {@code to} — the diff (spec §6.3).
     *
     * <p>{@code from} must be an ancestor of {@code to}, and is <b>exclusive</b>: the result is what happened after
     * it, up to and including {@code to}.
     *
     * <h2>A null {@code from} means "from the beginning"</h2>
     * The root version has no ancestor, so the operations it introduced cannot be asked for as a range with a
     * lower bound — and they are exactly what "every commit that touched this element" needs for the first commit.
     * Passing {@code null} asks for everything from the start of history through {@code to}, root included.
     *
     * <p>This was not expressible, and the gap was invisible because it was implicit. {@code HistoryModel.touches}
     * asks {@code changesBetween(parentOf(v), v)} for each row, {@code parentOf} is documented to return null for
     * the root, and {@code InMemoryHistoryGateway} happened to walk to the beginning when handed null — so the
     * behaviour worked against the in-memory double and threw against a real server. Element-scoped history had
     * never worked over HTTP; the exception was raised on the UI thread, where the workbench logged it and no test
     * could see it. {@code HistoryGatewayContract} now holds every binding to this.
     */
    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        return read(projectId, () -> {
            List<Version> chain = new ArrayList<>();
            Version cursor = provider.version(projectId, to);
            while (cursor != null && !cursor.id().equals(from)) {
                chain.add(cursor);
                cursor = cursor.previous() == null ? null : provider.version(projectId, cursor.previous());
            }
            if (cursor == null && from != null) {
                throw new IllegalArgumentException(from + " is not an ancestor of " + to);
            }
            Collections.reverse(chain);
            List<AbstractOperation> ops = new ArrayList<>();
            for (Version v : chain) {
                ops.addAll(v.changePackage().operations());
            }
            return ops;
        });
    }

    /** The ancestry of a branch head, oldest first (spec §6.3). */
    /**
     * One stored version by id, or {@code null} if this project has no such version.
     *
     * <p>Read-locked like every other read here, so a caller cannot observe a version mid-commit. Exists for
     * callers that want a version's <em>metadata</em> — notably its stored state digest — without paying for the
     * replay {@link #resolve} performs to materialise state.
     */
    public Version version(String projectId, VersionId versionId) {
        return read(projectId, () -> provider.version(projectId, versionId));
    }

    public List<Version> history(String projectId, String branchName) {
        return read(projectId, () -> {
            Branch branch = requireBranch(projectId, branchName);
            List<Version> chain = new ArrayList<>();
            Version cursor = provider.version(projectId, branch.head());
            while (cursor != null) {
                chain.add(cursor);
                cursor = cursor.previous() == null ? null : provider.version(projectId, cursor.previous());
            }
            Collections.reverse(chain);
            return chain;
        });
    }

    public List<Branch> branches(String projectId) {
        return read(projectId, () -> provider.branches(projectId));
    }

    public List<String> projects() {
        return provider.projectIds(); // cross-project listing; the registry is self-synchronized in the provider
    }

    /** Removes an entire project — its version log, branches, and registration (the project-delete op). */
    public void deleteProject(String projectId) {
        write(projectId, () -> {
            provider.deleteProject(projectId);
            return null;
        });
    }

    public int versionCount(String projectId) {
        return read(projectId, () -> provider.versionCount(projectId));
    }

    /**
     * Appends a new version carrying an externally-supplied snapshot and an empty change
     * package — the re-baseline used by metamodel migration (spec §13.4). Older versions
     * remain as read-only history.
     */
    public Version reBaseline(String projectId, String branchName, Project migratedState, LogMessage log) {
        return write(projectId, () -> {
            Branch branch = requireBranch(projectId, branchName);
            Version base = provider.version(projectId, branch.head());
            int seq = provider.versionCount(projectId);
            VersionId id = VersionId.of("v" + seq);
            // A migration appends no operations, so the chain carries forward unchanged — the history a client
            // replays did not gain anything to replay.
            Version version = new Version(id, branch.name(), seq, base.id(), null,
                    new ChangePackage(List.of(), log), Snapshot.of(migratedState, ProjectDigest.of(migratedState)),
                    HistoryChain.fold(base.historyChain(), List.of()));
            provider.append(projectId, version);
            provider.setBranchHead(projectId, branch.name(), id);
            return version;
        });
    }

    public Branch requireBranch(String projectId, String branchName) {
        return read(projectId, () -> {
            Branch branch = provider.branch(projectId, branchName);
            if (branch == null) {
                throw new IllegalArgumentException("no such branch: " + branchName + " in " + projectId);
            }
            return branch;
        });
    }
}
