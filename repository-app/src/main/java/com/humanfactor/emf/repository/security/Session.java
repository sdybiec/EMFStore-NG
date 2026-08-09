package com.humanfactor.emf.repository.security;

/**
 * An authenticated session (spec §10): the principal plus a bounded lifetime
 * ({@code issuedAt}..{@code expiresAt}) for expiry/refresh (spec §14.7).
 */
public record Session(SessionId id, String username, long issuedAt, long expiresAt) {

    public boolean isExpired(long now) {
        return now >= expiresAt;
    }
}
