package com.humanfactor.emf.repository.clientkit.session;

import com.humanfactor.emf.repository.clientkit.session.ClientSession.State;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The single client-side session state machine (ADR&nbsp;0006, Phase&nbsp;1): the login lifecycle, the transparent
 * re-auth blip that keeps identity, the terminal expiry, change-only listener events, and the guards that make
 * out-of-order transport events harmless.
 */
class ClientSessionTest {

    @Test
    void startsDisconnected() {
        ClientSession session = new ClientSession("localhost");
        assertSame(State.DISCONNECTED, session.state());
        assertFalse(session.isAuthenticated());
        assertTrue(session.username().isEmpty());
        assertEquals("localhost", session.serverId());
    }

    @Test
    void loginLifecycle() {
        ClientSession session = new ClientSession("localhost");
        session.authenticating();
        assertSame(State.AUTHENTICATING, session.state());
        assertFalse(session.isAuthenticated());

        session.authenticated("alice");
        assertSame(State.AUTHENTICATED, session.state());
        assertTrue(session.isAuthenticated());
        assertEquals("alice", session.username().orElseThrow());
    }

    @Test
    void badCredentialsReturnToDisconnected() {
        ClientSession session = new ClientSession("localhost");
        session.authenticating();
        session.authenticationFailed();
        assertSame(State.DISCONNECTED, session.state());
        assertTrue(session.username().isEmpty());
    }

    @Test
    void reauthenticationIsATransientBlipThatKeepsIdentity() {
        ClientSession session = new ClientSession("localhost");
        session.authenticated("alice");

        session.reauthenticating();
        assertSame(State.REAUTHENTICATING, session.state());
        assertTrue(session.isAuthenticated(), "identity is still held while reconnecting");
        assertEquals("alice", session.username().orElseThrow(), "the user is retained across the blip");

        session.reauthenticated();
        assertSame(State.AUTHENTICATED, session.state());
        assertTrue(session.isAuthenticated());
    }

    @Test
    void aRefusedReauthenticationExpiresTheIdentity() {
        ClientSession session = new ClientSession("localhost");
        session.authenticated("alice");
        session.reauthenticating();

        session.reauthenticationFailed();
        assertSame(State.EXPIRED, session.state());
        assertFalse(session.isAuthenticated(), "a refused re-auth loses the identity");
        assertTrue(session.username().isEmpty());
    }

    @Test
    void reauthTransitionsAreGuardedAgainstOutOfOrderEvents() {
        ClientSession session = new ClientSession("localhost");

        // No re-auth in flight: stray transport callbacks are no-ops, not corruptions.
        session.reauthenticating();
        assertSame(State.DISCONNECTED, session.state());
        session.reauthenticated();
        assertSame(State.DISCONNECTED, session.state());

        session.authenticated("alice");
        session.reauthenticated(); // not currently reauthenticating → ignored
        assertSame(State.AUTHENTICATED, session.state());
    }

    @Test
    void logoutClearsIdentity() {
        ClientSession session = new ClientSession("localhost");
        session.authenticated("alice");
        session.loggedOut();
        assertSame(State.DISCONNECTED, session.state());
        assertTrue(session.username().isEmpty());
    }

    @Test
    void listenersFireOnlyOnAChange() {
        ClientSession session = new ClientSession("localhost");
        List<State> seen = new ArrayList<>();
        session.addListener(seen::add);

        session.authenticating();
        session.authenticated("alice");
        session.reauthenticating();
        session.reauthenticating(); // already reauthenticating → no event
        session.reauthenticated();
        session.loggedOut();

        assertEquals(List.of(State.AUTHENTICATING, State.AUTHENTICATED, State.REAUTHENTICATING,
                State.AUTHENTICATED, State.DISCONNECTED), seen);
    }

    @Test
    void aThrowingListenerDoesNotBreakTheMachine() {
        ClientSession session = new ClientSession("localhost");
        session.addListener(state -> {
            throw new RuntimeException("bad listener");
        });
        boolean[] reached = {false};
        session.addListener(state -> reached[0] = true);
        session.authenticated("alice");
        assertSame(State.AUTHENTICATED, session.state());
        assertTrue(reached[0]);
    }
}
