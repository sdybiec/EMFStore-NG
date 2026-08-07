package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import java.time.Instant;

/**
 * Client-side session: binds a user + live {@link SessionId} to a {@link ServerRef} (spec §4.4).
 * The token is held in memory only; never persisted (spec §13.2).
 */
public final class UserSession {

    private final ServerRef server;
    private final String username;
    private SessionId session;
    private Instant expiresAt;

    public UserSession(ServerRef server, String username, SessionId session, Instant expiresAt) {
        this.server = server; this.username = username; this.session = session; this.expiresAt = expiresAt;
    }

    public ServerRef server() { return server; }
    public String username() { return username; }
    public SessionId session() { return session; }
    public Instant expiresAt() { return expiresAt; }

    public boolean isActive() {
        throw new UnsupportedOperationException("stub: UserSession.isActive — spec §4.4");
    }

    /** Obtain/refresh the session against the server (spec §4.4). */
    public static UserSession login(ServerInfo server, Credentials credentials) {
        throw new UnsupportedOperationException("stub: UserSession.login — spec §4.4");
    }
}
