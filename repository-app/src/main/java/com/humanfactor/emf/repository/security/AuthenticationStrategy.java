package com.humanfactor.emf.repository.security;

/**
 * Pluggable authentication (spec §10). Verifies credentials and returns the
 * authenticated principal (username), or throws {@link AuthenticationException}.
 *
 * <p>The shipped production default is LDAP; {@link InMemoryAuthenticationStrategy} is a
 * simple built-in used for embedding and tests.
 */
public interface AuthenticationStrategy {

    /** Verifies the credentials and returns the authenticated username. */
    String authenticate(Credentials credentials);
}
