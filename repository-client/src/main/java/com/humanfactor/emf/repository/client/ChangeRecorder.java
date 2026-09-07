package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * Change-recording backend SPI (spec §5.4). A recorder observes edits to a
 * {@link ProjectSpace}'s local model and appends the corresponding operations to its
 * pending list, grouping edits made within one command into a single composite.
 *
 * <p>Backends differ only in how edits are observed and where the composite boundary
 * falls:
 * <ul>
 *   <li>{@link ApiChangeRecorder} — the metamodel-agnostic default used here: edits go
 *       through an explicit editing API that mutates and records in one step.</li>
 *   <li>{@code NotificationChangeRecorder} (EMF) — records the same operations from EMF
 *       notifications, with command-stack boundaries as composites (spec §5.2).</li>
 *   <li>{@code TransactionalChangeRecorder} (EMF Transaction) — records the net change of a
 *       committed transaction as one composite (spec §5.4): the high-volume batch boundary,
 *       one durable write per transaction.</li>
 * </ul>
 */
public interface ChangeRecorder {

    /** Begins recording edits into the given project space. */
    void install(ProjectSpace projectSpace);

    /** Stops recording; the project space keeps its accumulated pending operations. */
    void uninstall();

    /** Opens a command boundary; edits until {@link #endComposite()} form one composite. */
    void beginComposite();

    /** Closes the current command boundary, emitting a composite operation. */
    void endComposite();

    /**
     * Stops recording until a matching {@link #resume()}.
     *
     * <p>On the SPI because bracketing an apply is a property every backend needs and only some had. It lived on
     * {@code NotificationChangeRecorder} alone, so the wrapper that exists to make the bracketing structural
     * could only accept that one class — and {@code CommandStackChangeRecorder}, which its own javadoc calls "the
     * notification recorder's intended production wiring", could not be bracketed at all.
     *
     * <p><b>Nesting counts.</b> Two suspends need two resumes. A boolean here is not merely imprecise: the inner
     * {@code finally} of a nested bracket un-suspends while the outer apply is still running, which silently
     * re-enables the echo the bracket exists to prevent.
     *
     * <p><b>What suspension costs.</b> Everything a backend would have recorded in the window is discarded — not
     * only the applied span it was opened for. A mutation made by anything else during an apply (a notification
     * listener maintaining a derived feature, say) is lost with it. {@link #droppedWhileSuspended()} is what makes
     * that visible rather than silent.
     */
    void suspend();

    /** Ends one {@link #suspend()}; recording resumes when the outermost is ended. */
    void resume();

    /** Whether recording is currently suspended. */
    boolean isSuspended();

    /**
     * How many operations this recorder has discarded while suspended, over its lifetime.
     *
     * <p>Not a defect count. Most of it is the applied span being correctly ignored — that is what suspension is
     * for. It is evidence, and the question it answers is the one nobody could answer before: whether anything is
     * being dropped <em>beyond</em> the span, and where. Deciding that soundly needs operation-level attribution;
     * this is the cheap measurement that says whether such a thing is worth building.
     */
    long droppedWhileSuspended();

    /**
     * Receives every operation discarded while suspended; null clears it.
     *
     * <p>On the SPI beside the count because the count answers "did anything extra happen" and this answers
     * "what". Reconciling a window against the span it applied needs the operations, not the total.
     *
     * <p>The sink runs inside the apply. It must not mutate the model: that is the hazard being measured, and
     * committing it from the instrument would be a peculiar way to find out.
     */
    void onDropped(java.util.function.Consumer<AbstractOperation> sink);
}
