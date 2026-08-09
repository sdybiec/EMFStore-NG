package com.humanfactor.emf.repository.security;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Simple built-in authentication against an in-memory user store (spec §10). The
 * production default is LDAP, which implements the same {@link AuthenticationStrategy}.
 */
public final class InMemoryAuthenticationStrategy implements AuthenticationStrategy {

    private final Map<String, String> users = new ConcurrentHashMap<>();

    /** Registers or updates a user's password. */
    public InMemoryAuthenticationStrategy addUser(String username, String password) {
        users.put(username, password);
        return this;
    }

    @Override
    public String authenticate(Credentials credentials) {
        String expected = users.get(credentials.username());
        if (expected == null || !Objects.equals(expected, credentials.password())) {
            throw new AuthenticationException("invalid credentials for " + credentials.username());
        }
        return credentials.username();
    }
}
