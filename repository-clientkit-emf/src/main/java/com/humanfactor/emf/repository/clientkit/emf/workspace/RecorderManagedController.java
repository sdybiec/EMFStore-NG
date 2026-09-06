package com.humanfactor.emf.repository.clientkit.emf.workspace;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;

import java.util.function.LongConsumer;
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
 *
 * <h2>Why {@code sync} suspends across its own commit, which looks like a contradiction and is not</h2>
 * It was read as one: {@code commit} keeps the recorder live to catch a concurrent edit, and {@code sync}
 * contains a commit and suspends across it. The resolution is that <b>neither path actually keeps such an
 * edit</b>. {@code SynchronizationController.doCommit} snapshots the pending log, sends it, and then calls
 * {@code clearPending()}, which clears the whole log rather than only what was committed — so an edit recorded
 * during a commit is recorded and then wiped a few lines later. Suspending across sync's commit loses exactly
 * the same edit; it does not lose a different or larger one.
 *
 * <p>So this asymmetry is left standing rather than "fixed". Making sync's commit live would have converted a
 * drop that is now counted ({@link #droppedDuringApplies()}) into one that is not, and called it an improvement.
 * The real defect is the scope of {@code clearPending}, and it is not in this class.
 *
 * <h2>What suspension still costs, now that it is measurable</h2>
 * Suspension is blanket: everything the recorder would have recorded in the window is discarded, not only the
 * span being applied. A mutation from anywhere else during an apply — an {@code ItemProvider} maintaining a
 * derived feature from {@code notifyChanged}, the failure EMFStore is known for — is lost with it, silently.
 * {@link #droppedDuringApplies()} and {@link #onApplyWindow(LongConsumer)} do not fix that; they make it
 * visible, which is the prerequisite for deciding whether it is worth fixing and how.
 */
public final class RecorderManagedController {

    private final ChangeRecorder recorder;
    private final SynchronizationController controller;
    private volatile LongConsumer applyWindowObserver; // null ⇒ drops are counted and not reported

    /**
     * Installs {@code recorder} on the controller's {@link ProjectSpace} and takes ownership of bracketing its
     * lifecycle. Construct this <em>after</em> the write-through resource is populated from the checkout, so the
     * initial population is not mistaken for local edits.
     */
    public RecorderManagedController(ChangeRecorder recorder, SynchronizationController controller) {
        this.recorder = recorder;
        this.controller = controller;
        recorder.install(controller.projectSpace());
    }

    /** The wrapped controller — the SPI seam for callers that need the raw sync engine. */
    public SynchronizationController controller() {
        return controller;
    }

    /** The recorder whose lifecycle this wrapper manages. */
    public ChangeRecorder recorder() {
        return recorder;
    }

    /**
     * Operations this wrapper's recorder has discarded while suspended, over its lifetime.
     *
     * <p>Not a defect count — most of it is the applied span being correctly ignored, which is the point of
     * suspending. It is the measurement that says whether anything is being dropped <em>beyond</em> the span.
     */
    public long droppedDuringApplies() {
        return recorder.droppedWhileSuspended();
    }

    /**
     * Called at the end of each apply window with the number of operations dropped in it; null clears it.
     *
     * <p>Per window rather than cumulative because that is the granularity a reader can act on: a window whose
     * drop count exceeds the span it applied is the shape worth investigating, and a lifetime total cannot show
     * which one it was. Deciding soundly whether a given drop was the span or a reaction to it needs
     * operation-level attribution, which this deliberately does not attempt.
     */
    public RecorderManagedController onApplyWindow(LongConsumer observer) {
        this.applyWindowObserver = observer;
        return this;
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
        long before = recorder.droppedWhileSuspended();
        recorder.suspend();
        try {
            return op.get();
        } finally {
            recorder.resume();
            LongConsumer observer = applyWindowObserver;
            if (observer != null) {
                observer.accept(recorder.droppedWhileSuspended() - before);
            }
        }
    }
}
