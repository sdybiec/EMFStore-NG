package com.humanfactor.emf.repository.security;

import java.util.Optional;
import java.util.Set;

/**
 * Persistence for locally-managed user credentials (spec §10; ADR&nbsp;0003) — the seam the {@code local}
 * authentication provider verifies against. Mirrors {@link SessionStore}/{@link AclStore}: a neutral interface
 * with an {@link InMemoryCredentialStore in-memory default} for development and tests, and a
 * {@link com.humanfactor.emf.repository.security.server.JdbcCredentialStore JDBC-backed} implementation for a
 * fleet, so every node authenticates against the same users.
 */
public interface CredentialStore {

    /** The stored credential for {@code username}, or empty if no such user. */
    Optional<StoredCredential> find(String username);

    /** Inserts or replaces the credential for {@link StoredCredential#username()} (an upsert). */
    void put(StoredCredential credential);

    /** Removes the credential for {@code username} if present; a no-op otherwise. */
    void remove(String username);

    /** Every username currently in the store — for the operator user-listing surface. */
    Set<String> usernames();
}
