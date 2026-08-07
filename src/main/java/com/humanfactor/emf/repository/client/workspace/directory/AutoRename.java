package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;

/** Deterministic offline auto-rename: suffix with a short hash of the node's own id (spec §6.5.5). */
public final class AutoRename {
    private AutoRename() {}

    public static String autoName(String name, ModelElementId id) {
        throw new UnsupportedOperationException("stub: AutoRename.autoName — spec §6.5.5");
    }
}
