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

import java.util.Map;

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
 */
final class ClientActor {

    private static final HeadlessMergePolicy REBASE_POLICY = new PreferLocalPolicy();
    private static final int MAX_ATTEMPTS = 16;

    private final String name;
    private final ProjectSpace space;
    private final SynchronizationController controller;
    private final EditGenerator generator;

    private int commits;
    private int rebases;

    private ClientActor(String name, ProjectSpace space, SynchronizationController controller,
                        EditGenerator generator) {
        this.name = name;
        this.space = space;
        this.controller = controller;
        this.generator = generator;
    }

    /** Checks the project out into a fresh local {@link ProjectSpace} and installs a neutral recorder + generator. */
    static ClientActor checkout(String name, String projectId, RepositoryService service, int index, int count,
                                boolean adversarial) {
        CheckoutResult co = service.checkout(projectId);
        ProjectSpace space = new ProjectSpace(projectId, co.project(), co.version());
        // Default wiring: AlwaysConflictDetection — every concurrent commit forces the rebase/merge path, which is
        // the conservative torture choice. A later ScenarioSpec knob can swap in FineGrainedConflictDetection.
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new ClientActor(name, space, controller,
                new EditGenerator(space, recorder, name, index, count, adversarial));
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
            CommitResult result = controller.commit(log);
            switch (result.status()) {
                case COMMITTED -> {
                    commits++;
                    return CommitResult.Status.COMMITTED;
                }
                case NOTHING_TO_COMMIT -> {
                    return CommitResult.Status.NOTHING_TO_COMMIT;
                }
                case REJECTED -> {
                    controller.update(REBASE_POLICY); // base moved: rebase pending onto head, then retry the commit
                    rebases++;
                }
            }
        }
        throw new IllegalStateException(name + " did not converge its commit within " + MAX_ATTEMPTS + " attempts");
    }

    /** Pulls forward to the current head; used in the final drain, where pending is already empty. */
    void drainToHead() {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            if (controller.update().status() == UpdateResult.Status.UP_TO_DATE) {
                return;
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
}
