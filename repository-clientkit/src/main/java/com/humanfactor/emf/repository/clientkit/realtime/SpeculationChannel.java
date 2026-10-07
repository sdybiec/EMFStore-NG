package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import java.util.List;

/**
 * A live, bidirectional speculation connection to one project (offline-client spec §10.6) — the channel
 * {@link SpeculativeShadow} was written against and did not have. The local client pushes the operations of its
 * <em>uncommitted</em> edit as they happen, and — through the {@link SpeculationTransport#open subscription it was
 * opened with} — receives its peers'.
 *
 * <p>The channel owns the stream numbering: {@link #speculate} stamps each frame with the next number, and
 * {@link #abandon} ends the stream so the next {@link #speculate} starts a fresh one at 1. A caller never sees a
 * sequence number, because a caller that could choose one could also silently desynchronise its peers' previews.
 *
 * <p>Nothing here is durable, acknowledged or retried. A send while disconnected is dropped, and the receivers find
 * out from the gap — {@link SpeculationFrame} explains why that is the designed behaviour rather than a shortcoming.
 */
public interface SpeculationChannel extends AutoCloseable {

    /**
     * Push the next operations of the local uncommitted edit to the project's peers.
     *
     * <p>Must be a non-empty, contiguous continuation of this editor's edit: the peers apply them in order on top of
     * what they already have. An empty list is refused rather than sent as a no-op frame, because a frame consumes a
     * stream number and a numbered no-op is indistinguishable on the wire from a lost frame.
     */
    void speculate(List<AbstractOperation> ops);

    /**
     * End the stream: the local edit was abandoned, so every peer drops its preview of it with no trace. Idempotent,
     * and the channel stays open for the next edit.
     */
    void abandon();

    /** Abandon and tear down the channel. Idempotent. */
    @Override
    void close();
}
