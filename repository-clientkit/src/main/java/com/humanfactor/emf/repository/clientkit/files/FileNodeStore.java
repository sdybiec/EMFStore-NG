package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.util.List;
import java.util.Set;

/**
 * The reserved-structure {@code File}-node CRUD seam behind {@link BlobService} (drill-down
 * {@code vellum-rcp-file-attachments.md} §4). Each method is an ordinary <em>recorded structure change</em>, so
 * attachments commit, check out, and merge with the project like any model. Keeps the service headless-testable;
 * the production binding {@link ProjectSpaceFileNodeStore} wraps a {@code ProjectSpace} + {@code DirectoryFacade}.
 */
public interface FileNodeStore {

    /**
     * Adds a {@code File} node under {@code folderPath} referencing {@code blobHash} (a recorded create). The bytes
     * are uploaded later, at commit time ({@link BlobService#uploadPending()}); only the reference is recorded now.
     */
    Attachment addFile(String folderPath, String name, String blobHash, long size, String contentType);

    /** Repoints a {@code File} node at new bytes — a Replace: set-attribute changes on {@code blobHash} and size. */
    void replace(ModelElementId id, String newBlobHash, long newSize);

    /** Deletes a {@code File} node (a recorded delete). The blob content lingers until GC (§7). */
    void remove(ModelElementId id);

    /** The {@code File} nodes directly under {@code folderPath}. */
    List<Attachment> list(String folderPath);

    /**
     * Every {@code blobHash} referenced by a {@code File} node anywhere in the current project state — the set
     * {@link BlobService#uploadPending()} scans to push cache-only content before a commit.
     */
    Set<String> referencedHashes();
}
