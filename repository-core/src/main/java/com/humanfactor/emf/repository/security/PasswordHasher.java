package com.humanfactor.emf.repository.security;

/**
 * One-way password hashing for the local credential store (spec §10; ADR&nbsp;0003). A password is turned into a
 * self-describing <em>verifier</em> string — algorithm, parameters, and per-password salt embedded — so the store
 * never holds anything recoverable and the hasher can evolve without a mass reset. The
 * {@link com.humanfactor.emf.repository.security.server.LocalPasswordAuthenticationStrategy local provider} calls
 * {@link #verify} on login and, when {@link #needsRehash} reports a below-target verifier, transparently upgrades
 * it with a fresh {@link #hash}.
 *
 * <p>The default is {@link Pbkdf2PasswordHasher} (JDK-only PBKDF2); a memory-hard implementation (Argon2id,
 * scrypt) drops in behind this seam without touching the strategy or the store.
 */
public interface PasswordHasher {

    /**
     * Hashes {@code password} into a fresh verifier string (a new random salt each call), so two equal passwords
     * produce different verifiers. The caller owns {@code password} and may clear it afterwards.
     */
    String hash(char[] password);

    /**
     * Constant-time check of {@code password} against a stored {@code verifier}. Returns {@code false} — never
     * throwing — for a wrong password or an unparseable/foreign verifier, so a caller cannot distinguish the two.
     */
    boolean verify(char[] password, String verifier);

    /**
     * Whether {@code verifier} was produced with weaker parameters (or a different algorithm) than this hasher's
     * current target — the signal to re-hash on a successful login. An unparseable verifier reports {@code true}.
     */
    boolean needsRehash(String verifier);
}
