package com.humanfactor.emf.repository.blob;

import java.util.Set;

/**
 * Content-addressed store for large attribute/attachment values (spec §14.6). Blobs are
 * immutable and deduplicated by hash; operations and snapshots reference the {@link BlobRef}
 * rather than the bytes, keeping change packages lean.
 */
public interface BlobStore {

    /** Stores bytes (deduplicated by content) and returns their reference. */
    BlobRef put(byte[] data);

    /** The bytes for a reference, or {@code null} if absent. */
    byte[] get(BlobRef ref);

    boolean contains(BlobRef ref);

    /** Removes blobs no longer referenced by any retained version; returns count collected. */
    int gc(Set<BlobRef> reachable);
}
