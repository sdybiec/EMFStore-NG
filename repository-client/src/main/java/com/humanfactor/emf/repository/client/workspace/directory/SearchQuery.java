package com.humanfactor.emf.repository.client.workspace.directory;

/** Faceted directory search (offline-client spec §6.4). Null facets match anything. */
public record SearchQuery(String text, String scopePath, NodeKind kind, String metamodel) {}
