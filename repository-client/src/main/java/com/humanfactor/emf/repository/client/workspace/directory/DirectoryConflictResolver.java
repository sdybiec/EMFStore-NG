package com.humanfactor.emf.repository.client.workspace.directory;

/** SPI — resolves one directory collision (offline-client spec §6.5.6). Headless default or interactive frontend. */
public interface DirectoryConflictResolver {
    Resolution resolve(Collision collision);
}
