package com.humanfactor.emf.repository.client.workspace.directory;

/** A sibling name-collision: the occupying node vs the incoming one (offline-client spec §6.5). */
public record Collision(DirNode existing, DirNode incoming) {}
