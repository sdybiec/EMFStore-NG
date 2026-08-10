package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * A merge conflict on a file attachment (drill-down {@code vellum-rcp-file-attachments.md} §8): two sides repointed
 * the same {@code File} node's {@code blobHash} at different bytes. Because {@code blobHash} is a plain attribute
 * this is an ordinary attribute conflict — there is no binary 3-way merge — so the Merge Wizard resolves it
 * <em>choose-side</em>: <em>Keep My file</em> ({@code ACCEPT_LOCAL}) or <em>Keep Their file</em>
 * ({@code ACCEPT_INCOMING}). This carries the per-side file metadata a wizard row shows instead of raw op text.
 */
public record FileConflict(ModelElementId fileId, String name, String localHash, long localSize,
                           String incomingHash, long incomingSize) {

    /** How many leading hash characters {@link #shortLocalHash()}/{@link #shortIncomingHash()} keep. */
    public static final int SHORT_HASH_LENGTH = 12;

    /** The two sides reference different content — always true for a real conflict, but cheap to assert. */
    public boolean differs() {
        return !java.util.Objects.equals(localHash, incomingHash);
    }

    public String shortLocalHash() {
        return shortHash(localHash);
    }

    public String shortIncomingHash() {
        return shortHash(incomingHash);
    }

    /** The first {@link #SHORT_HASH_LENGTH} characters of a content hash, elided — enough to tell two blobs apart. */
    public static String shortHash(String hash) {
        if (hash == null) {
            return "(none)";
        }
        return hash.length() <= SHORT_HASH_LENGTH ? hash : hash.substring(0, SHORT_HASH_LENGTH) + "…";
    }
}
