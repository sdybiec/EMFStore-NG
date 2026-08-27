package com.humanfactor.emf.repository.client.workspace.directory;

/** SPI — folder deletion policy: require-empty (default) vs cascade (offline-client spec §6.5.4, §15). */
public enum FolderDeletePolicy { REQUIRE_EMPTY, CASCADE }
