package com.humanfactor.emf.repository.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Issues and validates sessions (spec §10, §14.7). A session has a bounded lifetime;
 * {@link #resolve} rejects a missing or expired session. Time is injected so expiry is
 * deterministically testable.
 */
public final class SessionManager {

    private static final long DEFAULT_TTL_MILLIS = 30 * 60 * 1000L; // 30 minutes

    private final AuthenticationStrategy authentication;
    private final long ttlMillis;
    private final LongSupplier clock;
    private final Map<SessionId, Session> sessions = new ConcurrentHashMap<>();

    public SessionManager(AuthenticationStrategy authentication) {
        this(authentication, DEFAULT_TTL_MILLIS, System::currentTimeMillis);
    }

    public SessionManager(AuthenticationStrategy authentication, long ttlMillis, LongSupplier clock) {
        this.authentication = authentication;
        this.ttlMillis = ttlMillis;
        this.clock = clock;
    }

    /** Authenticates the credentials and opens a new session. */
    public Session login(Credentials credentials) {
        String username = authentication.authenticate(credentials);
        long now = clock.getAsLong();
        Session session = new Session(SessionId.create(), username, now, now + ttlMillis);
        sessions.put(session.id(), session);
        return session;
    }

    /** Resolves a live session, rejecting a missing or expired one. */
    public Session resolve(SessionId id) {
        Session session = sessions.get(id);
        if (session == null) {
            throw new AuthenticationException("no such session: " + id);
        }
        if (session.isExpired(clock.getAsLong())) {
            sessions.remove(id);
            throw new AuthenticationException("session expired: " + id);
        }
        return session;
    }

    /** Refreshes a live session's lease, returning the extended session. */
    public Session refresh(SessionId id) {
        Session current = resolve(id);
        long now = clock.getAsLong();
        Session extended = new Session(current.id(), current.username(), now, now + ttlMillis);
        sessions.put(id, extended);
        return extended;
    }

    /** Invalidates a session (logout / admin force-logout, spec §13.3). */
    public void logout(SessionId id) {
        sessions.remove(id);
    }
}
