package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1 (offline-client spec §4.4): login mints a session from the authenticator; expiry is clock-driven. */
class UserSessionTest {

    private static final ServerInfo SERVER = new ServerInfo("prod", "h", 8443, Protocol.HTTPS, "main");
    private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");

    /** Fake authenticator — no network; session id derived from the username. */
    private static final SessionAuthenticator FAKE =
        creds -> new SessionId("sess-" + creds.username());

    @Test void loginMintsSessionFromAuthenticator() {
        UserSession s = UserSession.login(SERVER, new Credentials("scott", "pw"),
                FAKE, Duration.ofMinutes(30), T0);
        assertEquals("scott", s.username());
        assertEquals(new SessionId("sess-scott"), s.session());
        assertEquals(new ServerRef("prod"), s.server());
        assertEquals(T0.plus(Duration.ofMinutes(30)), s.expiresAt());
    }

    @Test void activeBeforeExpiryInactiveAfter() {
        UserSession s = UserSession.login(SERVER, new Credentials("scott", "pw"),
                FAKE, Duration.ofMinutes(30), T0);
        assertTrue(s.isActive(T0.plusSeconds(60)));            // within ttl
        assertFalse(s.isActive(T0.plus(Duration.ofMinutes(31)))); // past expiry
    }

    @Test void defaultTtlLoginIsActiveNow() {
        UserSession s = UserSession.login(SERVER, new Credentials("scott", "pw"), FAKE);
        assertTrue(s.isActive());
        assertEquals(UserSession.DEFAULT_TTL, Duration.ofMinutes(30));
    }
}
