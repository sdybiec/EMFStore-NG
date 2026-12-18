package com.humanfactor.emf.repository.clientkit.files;

/**
 * The blob-bytes transport seam behind {@link BlobService} (drill-down {@code vellum-rcp-file-attachments.md}
 * §3, §4). Keeps the service headless-testable; the production binding {@link HttpBlobTransport} wraps
 * {@code RepositoryHttpClient.putBlob}/{@code getBlob} ({@code POST}/{@code GET /blobs}). Content is
 * content-addressed and deduplicated server-side, so uploading bytes already present is a no-op that returns the
 * same hash.
 */
public interface BlobTransport {

    /**
     * Uploads {@code bytes} and returns the server's content-addressed hash. Because the store is
     * content-addressed the returned hash equals {@link BlobService#sha256(byte[])} of the same bytes; the service
     * verifies this to catch any client/server hashing divergence.
     */
    String putBlob(byte[] bytes);

    /** Downloads a blob's bytes by hash, or {@code null} if the server has no such blob. */
    byte[] getBlob(String hash);

    /**
     * Uploads the content {@code in} supplies, read to the end, and returns the server's hash. The default reads it
     * whole into memory; a transport that can stream, such as {@link HttpBlobTransport}, overrides it.
     */
    default String putBlob(java.io.InputStream in) {
        try {
            return putBlob(in.readAllBytes());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException("cannot read attachment content", e);
        }
    }

    /**
     * Downloads a blob into {@code sink}; returns {@code false}, writing nothing, if the server has no such blob. The
     * default reads it whole into memory; a transport that can stream, such as {@link HttpBlobTransport}, overrides
     * it.
     */
    default boolean getBlob(String hash, java.io.OutputStream sink) throws java.io.IOException {
        byte[] bytes = getBlob(hash);
        if (bytes == null) {
            return false;
        }
        sink.write(bytes);
        return true;
    }
}
