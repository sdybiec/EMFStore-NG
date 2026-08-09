package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Revocation-by-user over the session store (spec §13.3; ADR&nbsp;0003 Phase&nbsp;2): removing all of one user's
 * sessions leaves every other user's sessions intact. {@link SessionManager#revokeUser} delegates to this.
 */
class SessionRevocationTest {

    private static Session session(String user) {
        return new Session(SessionId.create(), user, 0, Long.MAX_VALUE);
    }

    @Test
    void deleteByUserRemovesOnlyThatUsersSessions() {
        InMemorySessionStore store = new InMemorySessionStore();
        Session a1 = session("alice");
        Session a2 = session("alice");
        Session b1 = session("bob");
        store.save(a1);
        store.save(a2);
        store.save(b1);

        store.deleteByUser("alice");

        assertNull(store.find(a1.id()));
        assertNull(store.find(a2.id()));
        assertNotNull(store.find(b1.id()), "bob's session survives alice's revocation");
    }

    @Test
    void sessionManagerRevokeUserDelegatesToTheStore() {
        InMemorySessionStore store = new InMemorySessionStore();
        SessionManager sessions = new SessionManager(credentials -> credentials.username(), store);
        SessionId alice = sessions.login(new Credentials("alice", "")).id();
        SessionId bob = sessions.login(new Credentials("bob", "")).id();

        sessions.revokeUser("alice");

        assertThrows(AuthenticationException.class, () -> sessions.resolve(alice));
        assertNotNull(store.find(bob));
    }
}
