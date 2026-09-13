package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.api.UpdateSpan;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * A span fetched from a server, with the base it was fetched against — the value that travels between the two
 * halves of a split update.
 *
 * <h2>Why the base travels with the span</h2>
 * A span is only meaningful applied to the state it was computed from. Once the fetch and the apply are two calls,
 * a workspace can advance between them, and integrating operations onto a state nothing diffed them against
 * leaves a replica holding something no server ever produced — silently. Carrying the base makes that one
 * comparison to detect.
 *
 * <h2>Why it is not nested inside {@code SynchronizationController}</h2>
 * It was, and that was wrong: {@code SyncGateway} declares the split, and a seam whose type is nested inside one
 * concrete implementation obliges every other binding to name that implementation. The testkit's in-memory
 * gateway models a server as a list of spans and owns no controller at all; it can produce this record, and could
 * not have produced a controller's inner class without pretending to be one.
 */
public record PendingUpdate(UpdateSpan span, VersionId base) {
}
