package com.humanfactor.emf.repository.security;

import java.util.function.LongSupplier;

/**
 * Issues and validates sessions (spec §10, §14.7). A session has a bounded lifetime;
 * {@link #resolve} rejects a missing or expired session. Time is injected so expiry is
 * deterministically testable.
 *
 * <p>Sessions live in a pluggable {@link SessionStore}: the default is single-node in memory,
 * but a fleet of server nodes shares one {@link com.humanfactor.emf.repository.security.server.JdbcSessionStore JdbcSessionStore} so a session opened on any
 * node resolves on every node (spec §14 horizontal scale).
 */
public final class SessionManager {

    private static final long DEFAULT_TTL_MILLIS = 30 * 60 * 1000L; // 30 minutes

    private final AuthenticationStrategy authentication;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final SessionStore store;

    public SessionManager(AuthenticationStrategy authentication) {
        this(authentication, DEFAULT_TTL_MILLIS, System::currentTimeMillis, new InMemorySessionStore());
    }

    /** Uses a shared {@link SessionStore} (e.g. {@link com.humanfactor.emf.repository.security.server.JdbcSessionStore JdbcSessionStore}) with default lifetime. */
    public SessionManager(AuthenticationStrategy authentication, SessionStore store) {
        this(authentication, DEFAULT_TTL_MILLIS, System::currentTimeMillis, store);
    }

    public SessionManager(AuthenticationStrategy authentication, long ttlMillis, LongSupplier clock) {
        this(authentication, ttlMillis, clock, new InMemorySessionStore());
    }

    public SessionManager(AuthenticationStrategy authentication, long ttlMillis, LongSupplier clock,
                          SessionStore store) {
        this.authentication = authentication;
        this.ttlMillis = ttlMillis;
        this.clock = clock;
        this.store = store;
    }

    /** Authenticates the credentials and opens a new session. */
    public Session login(Credentials credentials) {
        String username = authentication.authenticate(credentials);
        long now = clock.getAsLong();
        Session session = new Session(SessionId.create(), username, now, now + ttlMillis);
        store.save(session);
        return session;
    }

    /** Resolves a live session, rejecting a missing or expired one. */
    public Session resolve(SessionId id) {
        Session session = store.find(id);
        if (session == null) {
            throw new AuthenticationException("no such session: " + id);
        }
        if (session.isExpired(clock.getAsLong())) {
            store.delete(id);
            throw new AuthenticationException("session expired: " + id);
        }
        return session;
    }

    /** Refreshes a live session's lease, returning the extended session. */
    public Session refresh(SessionId id) {
        Session current = resolve(id);
        long now = clock.getAsLong();
        Session extended = new Session(current.id(), current.username(), now, now + ttlMillis);
        store.save(extended);
        return extended;
    }

    /** Invalidates a session (logout / admin force-logout, spec §13.3). */
    public void logout(SessionId id) {
        store.delete(id);
    }

    /**
     * Revokes <em>every</em> session for {@code username} (spec §13.3) — invoked when a local user's password is
     * changed or reset, or the account is disabled or deleted, so outstanding sessions cannot outlive the change.
     */
    public void revokeUser(String username) {
        store.deleteByUser(username);
    }
}
