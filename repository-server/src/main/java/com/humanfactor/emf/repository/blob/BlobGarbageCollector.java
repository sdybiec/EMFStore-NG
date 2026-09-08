package com.humanfactor.emf.repository.blob;

import java.time.Duration;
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
    private final Duration minimumAge;

    /** Collects with {@link BlobStore#DEFAULT_UPLOAD_GRACE} — the operator-facing constructor. */
    public BlobGarbageCollector(BlobStore store, ReachableBlobs reachable) {
        this(store, reachable, BlobStore.DEFAULT_UPLOAD_GRACE);
    }

    /**
     * Collects with an explicit upload grace.
     *
     * <p>{@link Duration#ZERO} means "reachability alone decides", which is what a test of the <em>keep-set</em>
     * wants: it creates blobs and collects them in the same millisecond, and the grace would otherwise protect
     * every one of them and make the test say nothing. It is not a setting for a running server — see
     * {@link BlobStore#gc(java.util.Set, Duration)} for what the window is protecting against.
     */
    public BlobGarbageCollector(BlobStore store, ReachableBlobs reachable, Duration minimumAge) {
        this.store = Objects.requireNonNull(store, "store");
        this.reachable = Objects.requireNonNull(reachable, "reachable");
        this.minimumAge = Objects.requireNonNull(minimumAge, "minimumAge");
    }

    /**
     * Collects every blob that is outside the current keep-set and older than the grace; returns the number
     * removed.
     *
     * <p>The keep-set is computed <b>first</b> and the sweep follows, so a version committed in between is not in
     * it. That is safe only because the grace protects the blobs such a commit would reference — reachability
     * alone would delete them.
     */
    public int collect() {
        return store.gc(reachable.reachable(), minimumAge);
    }
}
