package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;

/** A node view over the reserved structure: id + label + kind + path (spec §6.1). */
public record DirNode(ModelElementId id, String name, NodeKind kind, String path) {}
