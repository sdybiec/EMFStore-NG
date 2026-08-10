package com.humanfactor.emf.repository.clientkit.files;

/**
 * Thrown by {@link BlobService#open(Attachment)} when an attachment's bytes are neither in the local cache nor on
 * the server (drill-down {@code vellum-rcp-file-attachments.md} §10). Carries the missing {@link #hash()} so the
 * UI can report it and offer a re-attach.
 */
public final class BlobUnavailableException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String hash;

    public BlobUnavailableException(String hash) {
        super("blob not available locally or on the server: " + hash);
        this.hash = hash;
    }

    /** The content-addressed hash whose bytes could not be found. */
    public String hash() {
        return hash;
    }
}
