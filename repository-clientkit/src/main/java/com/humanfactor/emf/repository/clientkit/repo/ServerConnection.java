package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.security.Credentials;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * A workbench connection to one Vellum server (drill-down {@code vellum-rcp-share-checkout.md} §7): a
 * {@link ServerInfo} plus the current {@link UserSession}. Login mints a session through the SDK's
 * {@link SessionAuthenticator} seam (the production binding wraps the HTTP {@code login} route; tests supply a
 * fake). The token lives only in memory and is never persisted (spec §13.2).
 *
 * <p>The bundled Local Vellum (M3) is just another {@code ServerConnection}, typically logged in as its
 * {@code admin/admin} operator so the trial works out of the box.
 */
public final class ServerConnection {

    private final ServerInfo server;
    private UserSession session; // null until login / after logout

    public ServerConnection(ServerInfo server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    public ServerInfo server() {
        return server;
    }

    public Optional<UserSession> session() {
        return Optional.ofNullable(session);
    }

    /** True when a live (non-expired) session is held. */
    public boolean isLoggedIn() {
        return session != null && session.isActive();
    }

    /** Authenticate with the default TTL and system clock, replacing any existing session. */
    public UserSession login(Credentials credentials, SessionAuthenticator authenticator) {
        this.session = UserSession.login(server, credentials, authenticator);
        return session;
    }

    /** Authenticate with an explicit TTL and clock (test-friendly). */
    public UserSession login(Credentials credentials, SessionAuthenticator authenticator,
                             Duration ttl, Instant now) {
        this.session = UserSession.login(server, credentials, authenticator, ttl, now);
        return session;
    }

    /** Drop the in-memory session; local editing is unaffected (spec §13.4). */
    public void logout() {
        session = null;
    }
}
