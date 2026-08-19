package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.it.torture.EditGenerator.OpKind;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.locks.Lock;

/**
 * One simulated user (design note §"Recommended shape", item 2). Wraps the Tier-A trio — a
 * {@link ProjectSpace} holding the local model + pending ops, an {@link ApiChangeRecorder} that turns edits into
 * operations, and a {@link SynchronizationController} over the shared in-process server. Edits are neutral
 * (metamodel-agnostic) here; the EMF driver ({@code NotificationChangeRecorder}/{@code CommandStackChangeRecorder})
 * is the other realization of the same edit intents and is deferred to a later increment.
 *
 * <p>{@link #sync} is the standard optimistic-commit-with-rebase loop: commit; if the base moved under us
 * ({@code REJECTED}), rebase pending onto the new head via {@link PreferLocalPolicy} and retry. This is what drives
 * divergent actors back to a single history and is exactly where a merge is exercised on every collision.
 *
 * <p>When a {@code durabilityDir} is set (the crash/restart axis), the pending log is mirrored to disk, and
 * {@link #crashAndRecover} models a process crash + restart: the live {@link ProjectSpace} is discarded and rebuilt
 * from the durable log via {@link ProjectSpace#recover}, replaying the recovered pending onto the base version's
 * snapshot. The recovered actor keeps editing and must still converge — the offline crash-recovery path (spec §14.2)
 * exercised end to end.
 */
final class ClientActor {

    private static final HeadlessMergePolicy REBASE_POLICY = new PreferLocalPolicy();
    private static final int MAX_ATTEMPTS = 16;

    private final String name;
    private final int index;
    private final int count;
    private final boolean adversarial;
    private final RepositoryService service;
    private final String projectId;
    private final Path durabilityDir; // null unless the crash/restart axis is on
    // Serializes this actor's individual server round-trips against the other actors', so a client's multi-call rebase
    // (headOf → getChanges → resolve) sees a consistent snapshot — the atomic-request semantics a real single server
    // gives over the wire but an in-process RepositoryService does not (its reads take no lock). Uncontended (and so a
    // no-op) on the single-threaded harness; shared across actors under real-thread contention (BarrierRunner).
    private final Lock server;

    private final ProjectSpace space;
    private final SynchronizationController controller;
    private final ApiChangeRecorder recorder;
    private final EditGenerator generator;

    private int commits;
    private int rebases;
    private int recoveries;

    private ClientActor(String name, int index, int count, boolean adversarial, RepositoryService service,
                        String projectId, Path durabilityDir, Lock server, ProjectSpace space,
                        SynchronizationController controller, ApiChangeRecorder recorder, EditGenerator generator) {
        this.name = name;
        this.index = index;
        this.count = count;
        this.adversarial = adversarial;
        this.service = service;
        this.projectId = projectId;
        this.durabilityDir = durabilityDir;
        this.server = server;
        this.space = space;
        this.controller = controller;
        this.recorder = recorder;
        this.generator = generator;
    }

    /**
     * Checks the project out into a fresh local {@link ProjectSpace} and installs a neutral recorder + generator.
     * {@code server} serializes this actor's server round-trips against the other actors' (see the field); pass a
     * shared lock under real-thread contention and an uncontended one on the single-threaded harness.
     */
    static ClientActor checkout(String name, String projectId, RepositoryService service, int index, int count,
                                boolean adversarial, Path durabilityDir, Lock server) {
        CheckoutResult co = service.checkout(projectId);
        ProjectSpace space = new ProjectSpace(projectId, co.project(), co.version());
        if (durabilityDir != null) {
            space.enableDurability(durabilityDir); // SYNC_EACH: each recorded op is durable before it is used
        }
        // Default wiring: AlwaysConflictDetection — every concurrent commit forces the rebase/merge path, which is
        // the conservative torture choice. A later ScenarioSpec knob can swap in FineGrainedConflictDetection.
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        EditGenerator generator = new EditGenerator(space, recorder, name, index, count, adversarial);
        return new ClientActor(name, index, count, adversarial, service, projectId, durabilityDir, server,
                space, controller, recorder, generator);
    }

    /**
     * Models a crash + restart: discard the live {@link ProjectSpace} and rebuild it from the durable pending log.
     * The recovered space replays its pending onto the base version's snapshot (fetched fresh from the server), so
     * the actor resumes with exactly the work it had recorded before the crash. Coverage and the commit/rebase tallies
     * carry over. A no-op when durability is off.
     */
    ClientActor crashAndRecover() {
        if (durabilityDir == null) {
            return this;
        }
        VersionId cachedBase = space.baseVersion();
        space.close(); // release the log handle — the OS would reclaim it on a real crash
        Project baseState = service.checkoutVersion(projectId, cachedBase).project();
        ProjectSpace recovered = ProjectSpace.recover(durabilityDir, baseState);
        ApiChangeRecorder newRecorder = new ApiChangeRecorder();
        newRecorder.install(recovered);
        SynchronizationController newController = new SynchronizationController(service, recovered);
        EditGenerator newGenerator = new EditGenerator(recovered, newRecorder, name, index, count, adversarial);
        newGenerator.counts().putAll(generator.counts()); // preserve catalog coverage across the restart
        ClientActor resumed = new ClientActor(name, index, count, adversarial, service, projectId, durabilityDir,
                server, recovered, newController, newRecorder, newGenerator);
        resumed.commits = commits;
        resumed.rebases = rebases;
        resumed.recoveries = recoveries + 1;
        return resumed;
    }

    /** Records a seeded burst of edits across the full operation catalog into the local pending list. */
    void edit(int count, long seed) {
        generator.emit(count, seed);
    }

    /** Per-kind coverage of the operations this actor has generated (for the catalog-coverage assertion). */
    Map<OpKind, Integer> coverage() {
        return generator.counts();
    }

    /** Optimistic commit with rebase-on-reject; returns the terminal commit status. */
    CommitResult.Status sync(LogMessage log) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            CommitResult result = lockedCommit(log);
            switch (result.status()) {
                case COMMITTED -> {
                    commits++;
                    return CommitResult.Status.COMMITTED;
                }
                case NOTHING_TO_COMMIT -> {
                    return CommitResult.Status.NOTHING_TO_COMMIT;
                }
                case REJECTED -> {
                    lockedRebase(); // base moved: rebase pending onto head, then retry the commit
                    rebases++;
                }
            }
        }
        throw new IllegalStateException(name + " did not converge its commit within " + MAX_ATTEMPTS + " attempts");
    }

    /** {@code controller.commit}, holding the server lock so the commit round-trip is atomic against peers. */
    private CommitResult lockedCommit(LogMessage log) {
        server.lock();
        try {
            return controller.commit(log);
        } finally {
            server.unlock();
        }
    }

    /** {@code controller.update(rebase)}, holding the server lock so the whole rebase reads one consistent snapshot. */
    private void lockedRebase() {
        server.lock();
        try {
            controller.update(REBASE_POLICY);
        } finally {
            server.unlock();
        }
    }

    /**
     * Best-effort optimistic commit for a <b>contended</b> round (real-thread {@link BarrierRunner}): the same
     * commit-then-rebase loop as {@link #sync}, but it does <em>not</em> throw when the attempt budget is spent — under
     * many actors racing the same base, losing every attempt this round is contention, not a bug. The pending simply
     * carries forward and lands in a later round or the single-threaded final drain (which uses {@link #sync}, where
     * convergence <em>is</em> required). Confined to this actor's own thread, so the {@code commits}/{@code rebases}
     * tallies stay single-writer.
     */
    CommitResult.Status trySync(LogMessage log) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            CommitResult result = lockedCommit(log);
            switch (result.status()) {
                case COMMITTED -> {
                    commits++;
                    return CommitResult.Status.COMMITTED;
                }
                case NOTHING_TO_COMMIT -> {
                    return CommitResult.Status.NOTHING_TO_COMMIT;
                }
                case REJECTED -> {
                    lockedRebase();
                    rebases++;
                }
            }
        }
        return CommitResult.Status.REJECTED; // lost the race this round — carry pending forward, no failure
    }

    /** Pulls forward to the current head; used in the final drain, where pending is already empty. */
    void drainToHead() {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            server.lock();
            try {
                if (controller.update().status() == UpdateResult.Status.UP_TO_DATE) {
                    return;
                }
            } finally {
                server.unlock();
            }
        }
        throw new IllegalStateException(name + " did not reach head within " + MAX_ATTEMPTS + " updates");
    }

    String name() {
        return name;
    }

    Project project() {
        return space.project();
    }

    boolean dirty() {
        return space.hasPendingOperations();
    }

    int commits() {
        return commits;
    }

    int rebases() {
        return rebases;
    }

    int recoveries() {
        return recoveries;
    }
}
