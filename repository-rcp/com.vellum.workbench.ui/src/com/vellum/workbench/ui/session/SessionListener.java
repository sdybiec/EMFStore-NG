package com.vellum.workbench.ui.session;

/**
 * Notified when {@link WorkbenchContext}'s repository session is published or cleared.
 *
 * <h2>The contract, which is the whole reason this is a named type</h2>
 * <b>A listener is notified on whatever thread published.</b> Every job, executor and shutdown hook in this
 * workbench may publish a session, so a listener that touches widgets must marshal onto its display itself —
 * {@code display.asyncExec}, or a helper that does. {@code WorkbenchContext}'s class note has always said so;
 * {@code SessionListenersRunOnThePublishersThreadTest} pins both halves, that listeners run on the publisher's
 * thread and that a widget touch from a worker fails with {@code ERROR_THREAD_INVALID_ACCESS}.
 *
 * <h2>Why not {@code Runnable}, which is what this was</h2>
 * The convention above was read from twelve sources and never derived, and that is not a hypothetical
 * weakness: a commit in this branch moved the orphan reclaim onto a job and wrapped its publish in an
 * {@code asyncExec} on the belief that notifying from a worker would be Invalid thread access — the opposite
 * of the documented contract, one file away. The {@code asyncExec} had to be withdrawn, and the entry that
 * withdrew it then said "all six registered listeners marshal" when there are <b>twelve</b>, of which three
 * had been read and four inferred.
 *
 * <p>A guard could not be derived while the seam took a raw {@code Runnable}. Every listener here is a
 * <em>method reference held in a field</em> and registered from a different method, so pairing a callback with
 * its registration needs field dataflow that {@code CallGraph} does not have; and the coarse alternative —
 * treating every {@code Runnable} in a registering class as a candidate — flags the body of every
 * {@code asyncExec}, which is the marshalling pattern itself.
 *
 * <p>Naming the type removes the problem rather than working around it. A method reference compiles to an
 * {@code invokedynamic} whose bootstrap names both the functional interface and the implementation method, so
 * {@code SessionListenerCallbacksMarshalTest} finds every callback exactly — no dataflow, and no confusion with
 * the plain {@code Runnable} an {@code asyncExec} body is. <b>The seam is named so the convention can be
 * checked instead of believed.</b>
 */
@FunctionalInterface
public interface SessionListener {

    /** The session was published or cleared. Called on the publishing thread — marshal before touching a widget. */
    void onSessionChanged();
}
