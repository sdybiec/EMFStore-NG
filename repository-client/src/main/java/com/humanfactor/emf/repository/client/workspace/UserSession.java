package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import java.time.Duration;
import java.time.Instant;

/**
 * Client-side session: binds a user + live {@link SessionId} to a {@link ServerRef} (offline-client spec §4.4).
 * The token is held in memory only; never persisted (spec §13.2). An expired session never blocks
 * local editing — it is re-established lazily at the next server call (spec §13.4).
 */
public final class UserSession {

    /** Default session lifetime, matching the server's SessionManager default (spec §14.7). */
    public static final Duration DEFAULT_TTL = Duration.ofMinutes(30);

    private final ServerRef server;
    private final String username;
    private final SessionId session;
    private final Instant expiresAt;

    public UserSession(ServerRef server, String username, SessionId session, Instant expiresAt) {
        this.server = server;
        this.username = username;
        this.session = session;
        this.expiresAt = expiresAt;
    }

    public ServerRef server() { return server; }
    public String username() { return username; }
    public SessionId session() { return session; }
    public Instant expiresAt() { return expiresAt; }

    /** Live at {@code now} when a token exists and has not expired (offline-client spec §4.4). */
    public boolean isActive(Instant now) {
        return session != null && now.isBefore(expiresAt);
    }

    public boolean isActive() { return isActive(Instant.now()); }

    /** Authenticate and mint a session with an explicit ttl and clock (test-friendly) (offline-client spec §4.4). */
    public static UserSession login(ServerInfo server, Credentials credentials,
                                    SessionAuthenticator authenticator, Duration ttl, Instant now) {
        SessionId id = authenticator.authenticate(credentials);
        return new UserSession(server.ref(), credentials.username(), id, now.plus(ttl));
    }

    /** Authenticate with the default ttl and the system clock (offline-client spec §4.4). */
    public static UserSession login(ServerInfo server, Credentials credentials,
                                    SessionAuthenticator authenticator) {
        return login(server, credentials, authenticator, DEFAULT_TTL, Instant.now());
    }
}
