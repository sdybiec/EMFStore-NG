package com.humanfactor.emf.repository.merge;

/**
 * Thrown when a {@link MergeAuditExport} fails its integrity check on import (spec §14.5): the events do not
 * reproduce the expected digest, or the export's own canonical/digest are inconsistent. Importing rejects a
 * tampered or corrupted trail rather than silently folding it into the local audit store.
 */
public class MergeAuditIntegrityException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public MergeAuditIntegrityException(String message) {
        super(message);
    }
}
