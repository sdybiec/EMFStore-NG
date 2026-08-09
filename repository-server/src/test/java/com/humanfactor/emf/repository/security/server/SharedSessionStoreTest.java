package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.security.SessionStore;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Horizontal scale: two {@link SessionManager}s standing in for two stateless server nodes share
 * one {@link JdbcSessionStore} (an H2 database). A session opened on one node resolves, refreshes,
 * and logs out on the other — the property a load-balanced fleet needs (spec §14.7).
 */
class SharedSessionStoreTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private final AtomicLong clock = new AtomicLong(0);
    private SessionManager nodeA;
    private SessionManager nodeB;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:sessions-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        SessionStore shared = new JdbcSessionStore(ds); // one store, two "nodes"

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        nodeA = new SessionManager(users, 1000, clock::get, shared);
        nodeB = new SessionManager(users, 1000, clock::get, shared);
    }

    @Test
    void sessionOpenedOnOneNodeResolvesOnAnother() {
        Session s = nodeA.login(new Credentials("alice", "pw"));
        Session onB = nodeB.resolve(s.id());
        assertEquals("alice", onB.username());
        assertEquals(s, onB);
    }

    @Test
    void logoutOnOneNodeInvalidatesEverywhere() {
        Session s = nodeA.login(new Credentials("alice", "pw"));
        nodeB.logout(s.id());
        assertThrows(AuthenticationException.class, () -> nodeA.resolve(s.id()));
    }

    @Test
    void refreshOnOneNodeExtendsTheLeaseSeenByAnother() {
        Session s = nodeA.login(new Credentials("alice", "pw")); // issued 0, expires 1000
        clock.set(900);
        nodeB.refresh(s.id()); // extend on node B → expires 1900
        clock.set(1500);       // would have expired at 1000 without the refresh
        assertEquals("alice", nodeA.resolve(s.id()).username()); // still live on node A
    }

    @Test
    void expiredSessionIsRejectedOnAnyNode() {
        Session s = nodeA.login(new Credentials("alice", "pw")); // expires 1000
        clock.set(1500);
        assertThrows(AuthenticationException.class, () -> nodeB.resolve(s.id()));
    }
}
