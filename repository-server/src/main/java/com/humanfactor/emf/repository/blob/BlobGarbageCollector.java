package com.humanfactor.emf.repository.blob;

import java.util.Objects;

/**
 * Runs a blob garbage-collection pass (spec §14.6): sweeps the {@link BlobStore}, keeping every blob in the
 * {@link ReachableBlobs} keep-set and collecting the rest. This is the caller the store's {@link BlobStore#gc}
 * always expected — the reachability set ({@code FileNodes.reachableBlobHashes} over all retained versions) is
 * computed by the injected {@link ReachableBlobs}, so an operator wires
 * {@code new BlobGarbageCollector(store, new RepositoryReachableBlobs(service)).collect()} to reclaim the space of
 * attachments no version references any longer.
 *
 * <p>Collection is safe against the history invariant: because the keep-set unions across <em>all</em> retained
 * versions, a blob referenced only by an older version — not the head — is retained, so checking out history never
 * finds a dangling attachment.
 */
public final class BlobGarbageCollector {

    private final BlobStore store;
    private final ReachableBlobs reachable;

    public BlobGarbageCollector(BlobStore store, ReachableBlobs reachable) {
        this.store = Objects.requireNonNull(store, "store");
        this.reachable = Objects.requireNonNull(reachable, "reachable");
    }

    /** Collects every blob outside the current keep-set; returns the number of blobs removed. */
    public int collect() {
        return store.gc(reachable.reachable());
    }
}
