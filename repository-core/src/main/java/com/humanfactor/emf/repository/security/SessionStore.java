package com.humanfactor.emf.repository.security;

/**
 * Backing store for authenticated sessions (spec §10, §14.7). Extracting it as an SPI lets a
 * fleet of stateless server nodes share one session store, so a session opened on any node is
 * resolvable on every other — the requirement for horizontal scale behind a load balancer.
 *
 * <p>The default is {@link InMemorySessionStore} (single node); the shared production binding is
 * {@link com.humanfactor.emf.repository.security.server.JdbcSessionStore JdbcSessionStore} (any JDBC datasource), mirroring how persistence is a seam (§12).
 */
public interface SessionStore {

    /** Inserts or replaces a session (login and refresh both call this). */
    void save(Session session);

    /** The stored session for {@code id}, or {@code null} if absent. */
    Session find(SessionId id);

    /** Removes a session (logout, force-logout, or expiry eviction). */
    void delete(SessionId id);

    /**
     * Removes <em>every</em> session belonging to {@code username} — the revocation a password change/reset,
     * an account disable, or a delete triggers (spec §13.3). Fleet-wide when the store is shared.
     */
    void deleteByUser(String username);
}
