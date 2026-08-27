package com.humanfactor.emf.repository.client.workspace.exchange;

/** Policy when an imported project's local name already maps to a different project (offline-client spec §9.8). */
public enum OnImportConflict { FAIL, SKIP, RENAME }
