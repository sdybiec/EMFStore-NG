package com.humanfactor.emf.repository.model;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The reserved-structure {@code File} node vocabulary and blob reachability (offline-client spec §9.5; drill-down
 * {@code vellum-rcp-file-attachments.md}). A {@code File} is an ordinary structure element — type {@link #TYPE}
 * with a {@link #BLOB_HASH} attribute holding a content-addressed blob hash — so it versions with the project
 * like any model, and a conflict on its hash is an ordinary attribute conflict.
 *
 * <p>Because the reference is a plain attribute, blob retention only needs to know which hashes are still
 * referenced. {@link #reachableBlobHashes} collects the {@code blobHash} of every {@code File} node in a project
 * state; the overload unions across all retained versions, giving the set a blob GC must treat as reachable so an
 * attachment referenced only by history is never collected. Lives in core so both the client (which creates File
 * nodes) and the server (which runs GC) can use it without a cross-module dependency.
 */
public final class FileNodes {

    /** The reserved-structure element type of a file attachment. */
    public static final String TYPE = "File";

    /** Attribute: the content-addressed blob hash — the only link to the file's bytes. */
    public static final String BLOB_HASH = "blobHash";

    /** Attribute: the file size in bytes. */
    public static final String SIZE = "size";

    /** Attribute: the best-effort content type. */
    public static final String CONTENT_TYPE = "contentType";

    private FileNodes() {
    }

    public static boolean isFile(ModelElement element) {
        return element != null && TYPE.equals(element.type());
    }

    /** Every blob hash referenced by a File node in this project state. */
    public static Set<String> reachableBlobHashes(Project project) {
        Set<String> hashes = new LinkedHashSet<>();
        for (ModelElementId id : project.elementIds()) {
            ModelElement element = project.element(id);
            if (isFile(element)) {
                Object hash = element.getAttribute(BLOB_HASH);
                if (hash != null) {
                    hashes.add(hash.toString());
                }
            }
        }
        return hashes;
    }

    /** The union of {@link #reachableBlobHashes(Project)} across all retained versions — the GC keep-set. */
    public static Set<String> reachableBlobHashes(Iterable<Project> versions) {
        Set<String> hashes = new LinkedHashSet<>();
        for (Project version : versions) {
            hashes.addAll(reachableBlobHashes(version));
        }
        return hashes;
    }
}
