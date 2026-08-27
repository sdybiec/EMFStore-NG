package com.humanfactor.emf.repository.client.workspace.directory;

/** Collision-resolution strategy for move/rename (offline-client spec §6.5.4). */
public enum OnConflict { FAIL, SKIP, RENAME, REPLACE, MERGE }
