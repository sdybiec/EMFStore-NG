package com.humanfactor.emf.repository.blob;

import com.humanfactor.emf.repository.api.BlobRef;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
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

    /**
     * How long a blob is protected from collection after it is stored — the window a client has to upload an
     * attachment and then commit the version that references it.
     *
     * <p>Twenty-four hours, and generous on purpose. The cost of being too generous is disk that stays used a
     * little longer; the cost of being too mean is a committed version pointing at bytes that no longer exist,
     * which nothing can repair. Git makes the same trade with {@code gc.pruneExpire}, at two weeks.
     */
    Duration DEFAULT_UPLOAD_GRACE = Duration.ofHours(24);

    /**
     * Removes blobs that no retained version references <b>and</b> that are older than {@code minimumAge};
     * returns the count collected.
     *
     * <h2>Why an age and not just reachability</h2>
     * Attaching a file is two round trips: the bytes are uploaded and hashed first, and only the commit that
     * follows makes any version reference them. In between, the blob is legitimately unreachable — the keep-set
     * is computed from committed versions and cannot see an upload in flight — so a collection pass scheduled in
     * that window deletes it, the commit then succeeds because nothing checks, and the repository holds a version
     * whose File node names bytes that are gone.
     *
     * <p>That interval is however long the client takes between the two calls: a large attachment on a slow link,
     * a user who attaches and keeps editing, an offline client that uploads on reconnect and commits after a
     * merge. Minutes, not microseconds — and an always-on server has no quiescent moment to schedule around. So
     * the store, which is the only party that knows when each blob arrived, holds a new one long enough for its
     * commit to arrive.
     *
     * <p>Storing content that is already present <em>refreshes</em> its age. A second client uploading the same
     * bytes deduplicates to the existing blob and is about to reference it, so the clock that matters is the most
     * recent upload rather than the first.
     */
    int gc(Set<BlobRef> reachable, Duration minimumAge);

    /**
     * Removes blobs no longer referenced by any retained version, protecting recent uploads
     * ({@link #DEFAULT_UPLOAD_GRACE}); returns count collected.
     *
     * <p>The default is the safe one deliberately. An existing caller that says only "collect what is
     * unreferenced" means it about the repository's history, not about bytes that arrived a second ago, and
     * should not have to learn about upload windows to avoid destroying them.
     */
    default int gc(Set<BlobRef> reachable) {
        return gc(reachable, DEFAULT_UPLOAD_GRACE);
    }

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
