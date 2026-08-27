package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * Thrown by the no-clobber default when a move/rename/create would duplicate a sibling name
 * (offline-client spec §6.5). Carries the occupying node's id and a deterministic suggested name so a caller
 * (or CLI) can offer a resolution.
 */
public final class DirectoryCollisionException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient ModelElementId existing;
    private final String suggestedName;

    public DirectoryCollisionException(String path, ModelElementId existing, String suggestedName) {
        super("name already exists at " + path + " (try \"" + suggestedName + "\")");
        this.existing = existing;
        this.suggestedName = suggestedName;
    }

    public ModelElementId existing() { return existing; }
    public String suggestedName() { return suggestedName; }
}
