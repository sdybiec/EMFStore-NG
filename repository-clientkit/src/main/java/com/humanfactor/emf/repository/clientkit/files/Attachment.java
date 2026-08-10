package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * A navigator view of a {@code File} node in the reserved structure (drill-down
 * {@code vellum-rcp-file-attachments.md} §2): the versioned <em>reference</em> to a content-addressed blob, not
 * the bytes. {@link #blobHash()} is the only link to content; the bytes are fetched lazily on
 * {@link BlobService#open(Attachment)}. All fields are ordinary structure attributes, so an attachment versions,
 * checks out, and merges (choose-side) like any model element.
 */
public record Attachment(ModelElementId id, String name, String path, String blobHash, long size,
                         String contentType) {
}
