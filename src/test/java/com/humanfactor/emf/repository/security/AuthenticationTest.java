package com.humanfactor.emf.repository.security;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AuthenticationTest {

    private InMemoryAuthenticationStrategy users() {
        return new InMemoryAuthenticationStrategy().addUser("scott", "secret");
    }

    @Test
    void validCredentialsAuthenticate() {
        assertEquals("scott", users().authenticate(new Credentials("scott", "secret")));
    }

    @Test
    void invalidCredentialsRejected() {
        assertThrows(AuthenticationException.class,
                () -> users().authenticate(new Credentials("scott", "wrong")));
        assertThrows(AuthenticationException.class,
                () -> users().authenticate(new Credentials("nobody", "secret")));
    }

    @Test
    void loginResolveAndLogout() {
        SessionManager sm = new SessionManager(users());
        Session s = sm.login(new Credentials("scott", "secret"));
        assertEquals(s, sm.resolve(s.id()));
        sm.logout(s.id());
        assertThrows(AuthenticationException.class, () -> sm.resolve(s.id()));
    }

    @Test
    void expiredSessionIsRejected() {
        AtomicLong now = new AtomicLong(0);
        SessionManager sm = new SessionManager(users(), 1000, now::get);
        Session s = sm.login(new Credentials("scott", "secret"));
        now.set(500);
        assertEquals(s, sm.resolve(s.id())); // still live
        now.set(1500);
        assertThrows(AuthenticationException.class, () -> sm.resolve(s.id()));
    }

    @Test
    void refreshExtendsTheLease() {
        AtomicLong now = new AtomicLong(0);
        SessionManager sm = new SessionManager(users(), 1000, now::get);
        Session s = sm.login(new Credentials("scott", "secret"));
        now.set(900);
        sm.refresh(s.id());
        now.set(1500); // would have expired without refresh
        assertEquals("scott", sm.resolve(s.id()).username());
    }
}
