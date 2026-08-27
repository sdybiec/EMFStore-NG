package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;

/** One search hit, carrying the full path (offline-client spec §6.4). */
public record SearchResult(ModelElementId id, String path, NodeKind kind) {}
