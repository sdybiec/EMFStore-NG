package com.humanfactor.emf.repository.client.workspace.credential;

import java.util.Optional;

/** SPI — persists secrets keyed per (serverId, username) (spec §13.3). */
public interface CredentialStore {
    void store(String serverId, String username, Secret secret);
    Optional<Secret> load(String serverId, String username);
    void delete(String serverId, String username);
}
