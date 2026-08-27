package com.humanfactor.emf.repository.client.workspace.credential;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Test/embedded default: process-only, never written to disk (spec §13.3). */
public final class InMemoryCredentialStore implements CredentialStore {

    private final Map<String, Secret> secrets = new ConcurrentHashMap<>();

    static String key(String serverId, String username) {
        return serverId + " " + username;
    }

    @Override public void store(String serverId, String username, Secret secret) {
        secrets.put(key(serverId, username), secret);   // overwrite = rotation (offline-client spec §13.8)
    }

    @Override public Optional<Secret> load(String serverId, String username) {
        return Optional.ofNullable(secrets.get(key(serverId, username)));
    }

    @Override public void delete(String serverId, String username) {
        secrets.remove(key(serverId, username));
    }
}
