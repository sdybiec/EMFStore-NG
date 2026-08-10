package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.client.workspace.SessionAuthenticator;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Headless coverage of {@link ServerConnection} login/logout over the {@link SessionAuthenticator} seam. */
class ServerConnectionTest {

    private static final ServerInfo SERVER = new ServerInfo("srv", "localhost", 8443, Protocol.HTTPS, "repo");
    private static final Credentials CREDS = new Credentials("alice", "pw");
    private static final SessionAuthenticator OK = creds -> SessionId.create();

    @Test
    void loginEstablishesActiveSession() {
        ServerConnection connection = new ServerConnection(SERVER);
        assertFalse(connection.isLoggedIn());

        connection.login(CREDS, OK);

        assertTrue(connection.isLoggedIn());
        assertTrue(connection.session().isPresent());
        assertEquals("alice", connection.session().orElseThrow().username());
    }

    @Test
    void logoutClearsSession() {
        ServerConnection connection = new ServerConnection(SERVER);
        connection.login(CREDS, OK);
        connection.logout();
        assertFalse(connection.isLoggedIn());
        assertTrue(connection.session().isEmpty());
    }

    @Test
    void expiredSessionIsNotLoggedIn() {
        ServerConnection connection = new ServerConnection(SERVER);
        // Mint a session that already expired: issued an hour ago with a 30-minute TTL.
        connection.login(CREDS, OK, Duration.ofMinutes(30), Instant.now().minus(Duration.ofHours(1)));
        assertFalse(connection.isLoggedIn(), "an expired token does not count as logged in");
        assertTrue(connection.session().isPresent(), "the (stale) session object is still retained");
    }

    @Test
    void reloginReplacesSession() {
        ServerConnection connection = new ServerConnection(SERVER);
        var first = connection.login(CREDS, OK);
        var second = connection.login(CREDS, OK);
        assertTrue(connection.isLoggedIn());
        assertEquals(second.session(), connection.session().orElseThrow().session());
        assertFalse(first.session().equals(second.session()), "a fresh session id is minted");
    }
}
