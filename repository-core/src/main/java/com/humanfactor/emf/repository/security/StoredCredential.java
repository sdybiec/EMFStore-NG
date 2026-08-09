package com.humanfactor.emf.repository.security;

/**
 * A user's persisted credential in the local store (spec §10; ADR&nbsp;0003): the username, the one-way
 * {@link PasswordHasher} verifier string (never a recoverable password), and whether the account may log in.
 * Deliberately minimal for the authenticate path — failed-attempt/lockout and password-policy fields are a later
 * phase.
 */
public record StoredCredential(String username, String verifier, boolean enabled) {
}
