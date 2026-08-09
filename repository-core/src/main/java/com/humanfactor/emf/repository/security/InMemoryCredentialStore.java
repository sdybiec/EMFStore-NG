package com.humanfactor.emf.repository.security;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link CredentialStore} for development and tests — verifiers still hashed (this holds
 * {@link StoredCredential}s, never plaintext), just not persisted or shared across nodes. The
 * {@link com.humanfactor.emf.repository.security.server.JdbcCredentialStore JDBC store} is the fleet-shared
 * production counterpart.
 */
public final class InMemoryCredentialStore implements CredentialStore {

    private final ConcurrentHashMap<String, StoredCredential> users = new ConcurrentHashMap<>();

    @Override
    public Optional<StoredCredential> find(String username) {
        return Optional.ofNullable(users.get(username));
    }

    @Override
    public void put(StoredCredential credential) {
        users.put(credential.username(), credential);
    }

    @Override
    public void remove(String username) {
        users.remove(username);
    }

    @Override
    public Set<String> usernames() {
        return Set.copyOf(users.keySet());
    }
}
