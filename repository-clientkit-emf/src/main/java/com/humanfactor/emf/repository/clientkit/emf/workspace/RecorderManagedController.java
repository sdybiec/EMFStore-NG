package com.humanfactor.emf.repository.clientkit.emf.workspace;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;

import java.util.function.Supplier;

/**
 * A {@link SynchronizationController} whose incoming-applying operations are bracketed by a
 * {@link NotificationChangeRecorder}'s {@code suspend}/{@code resume} — the fix for the single most dangerous
 * manual step in the EMF binding (golden-paths design note §Option 2).
 *
 * <p><b>The footgun.</b> With a live write-through {@code EmfProject}, an {@code update()} / {@code resolve()} /
 * {@code sync()} <em>applies</em> an incoming operation span straight onto the EMF model. Every such mutation fires
 * an EMF notification — and if the notification recorder is still listening, it re-records those applied ops as
 * fresh local edits, so the incoming span echoes back into the pending log and the next commit re-sends it. The
 * recorder must therefore be suspended for the duration of any apply. It is invisible in the type system, and it is
 * the first thing every EMF integrator hits.
 *
 * <p>This wrapper makes the discipline structural: it installs the recorder on construction and routes every
 * incoming-applying verb through {@link #suspended(Supplier)}, so a caller cannot forget. {@link #commit(LogMessage)}
 * is <em>not</em> bracketed — a commit reads the pending log and sends it upward, applying nothing locally, so the
 * recorder must stay live to capture any concurrent edit. Reusable on its own for any write-through EMF consumer;
 * {@link EmfWorkspaceProject} composes it.
 */
public final class RecorderManagedController {

    private final NotificationChangeRecorder recorder;
    private final SynchronizationController controller;

    /**
     * Installs {@code recorder} on the controller's {@link ProjectSpace} and takes ownership of bracketing its
     * lifecycle. Construct this <em>after</em> the write-through resource is populated from the checkout, so the
     * initial population is not mistaken for local edits.
     */
    public RecorderManagedController(NotificationChangeRecorder recorder, SynchronizationController controller) {
        this.recorder = recorder;
        this.controller = controller;
        recorder.install(controller.projectSpace());
    }

    /** The wrapped controller — the SPI seam for callers that need the raw sync engine. */
    public SynchronizationController controller() {
        return controller;
    }

    /** The recorder whose lifecycle this wrapper manages. */
    public NotificationChangeRecorder recorder() {
        return recorder;
    }

    /** Optimistic commit — <em>not</em> suspended: it applies nothing locally, so the recorder stays live. */
    public CommitResult commit(LogMessage log) {
        return controller.commit(log);
    }

    /** Update under a policy, recorder suspended around the apply. */
    public UpdateResult update(HeadlessMergePolicy policy) {
        return suspended(() -> controller.update(policy));
    }

    /** Update against a fast-forwardable head, recorder suspended around the apply. */
    public UpdateResult update() {
        return suspended(controller::update);
    }

    /** Resolve the divergence under a policy, recorder suspended around the apply. */
    public MergeResult resolve(HeadlessMergePolicy policy) {
        return suspended(() -> controller.resolve(policy));
    }

    /** Locked update-then-commit (abort on hard conflict), recorder suspended around the update's apply. */
    public SyncResult sync(LogMessage log) {
        return suspended(() -> controller.sync(log));
    }

    /** Locked update-then-commit under a merge policy, recorder suspended around the merge's apply. */
    public SyncResult sync(LogMessage log, HeadlessMergePolicy policy) {
        return suspended(() -> controller.sync(log, policy));
    }

    /**
     * Run {@code op} with the recorder suspended, resuming it even if {@code op} throws. Exposed for callers that
     * apply an incoming span through a path this wrapper does not name.
     */
    public <T> T suspended(Supplier<T> op) {
        recorder.suspend();
        try {
            return op.get();
        } finally {
            recorder.resume();
        }
    }
}
