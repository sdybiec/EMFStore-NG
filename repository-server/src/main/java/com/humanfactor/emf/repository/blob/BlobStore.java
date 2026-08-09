package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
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

    /**
     * Streams a blob in from {@code data} and returns its reference (spec §14.6). The default
     * buffers the stream, so it inherits any bound the caller placed on the stream; a production
     * store (filesystem/object store) overrides this to stream straight to storage while hashing,
     * never holding the whole blob in memory.
     */
    default BlobRef put(InputStream data) {
        try {
            return put(data.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read blob stream", e);
        }
    }

    /**
     * Opens a blob for streaming out, or {@code null} if absent (spec §14.6). The default wraps
     * the in-memory bytes; a production store returns a stream backed directly by storage.
     */
    default InputStream open(BlobRef ref) {
        byte[] data = get(ref);
        return data == null ? null : new ByteArrayInputStream(data);
    }
}
