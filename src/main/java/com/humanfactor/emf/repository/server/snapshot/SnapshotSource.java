package com.humanfactor.emf.repository.server.snapshot;

import com.humanfactor.emf.repository.server.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The checkout half of the repository, extracted so a streaming transport can bootstrap a fresh client
 * (spec §3.2, §7). {@link RepositoryEndpoint} carries the <em>synchronizing</em> operations a client
 * needs once it already holds the baseline (commit / head / getChanges / lock); this carries the two
 * that hand a client that baseline in the first place — the full project snapshot at a branch head or a
 * specific version.
 *
 * <p>It is a separate interface on purpose: the sync operations marshal small change packages and suit a
 * request/response RPC proxy, whereas a whole-project snapshot can be very large and wants a streaming
 * wire (element-by-element, never one buffered body). Splitting them lets a transport expose the
 * snapshot over a streaming endpoint while keeping the chatty sync calls on the RPC binding, without one
 * interface forcing the other's marshaling. {@link RepositoryService} implements both.
 */
public interface SnapshotSource {

    /** The full project snapshot at the head of {@code branch} (spec §7). */
    CheckoutResult checkout(String projectId, String branch);

    /** The full project snapshot at a specific {@code version} (spec §7). */
    CheckoutResult checkoutVersion(String projectId, VersionId version);
}
