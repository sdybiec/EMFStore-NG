package com.humanfactor.emf.repository.security;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Single-node, in-memory {@link SessionStore} (spec §10) — the default. Fine for one server
 * process; a fleet shares a {@link com.humanfactor.emf.repository.security.server.JdbcSessionStore JdbcSessionStore} instead.
 */
public final class InMemorySessionStore implements SessionStore {

    private final Map<SessionId, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public void save(Session session) {
        sessions.put(session.id(), session);
    }

    @Override
    public Session find(SessionId id) {
        return sessions.get(id);
    }

    @Override
    public void delete(SessionId id) {
        sessions.remove(id);
    }

    @Override
    public void deleteByUser(String username) {
        sessions.values().removeIf(s -> s.username().equals(username));
    }
}
