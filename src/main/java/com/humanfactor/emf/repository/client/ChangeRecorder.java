package com.humanfactor.emf.repository.client;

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
}
