package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Fleet-wide revocation over the shared session store (spec §13.3; ADR&nbsp;0003 Phase&nbsp;2):
 * {@link JdbcSessionStore#deleteByUser} removes exactly one user's sessions, so a password change or disable made
 * on any node invalidates that user's sessions on every node.
 */
class JdbcSessionRevocationTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcSessionStore store;

    @BeforeEach
    void setUp() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:sess-revoke-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        store = new JdbcSessionStore(ds);
    }

    @Test
    void deleteByUserRemovesOnlyThatUsersSessions() {
        SessionId a1 = SessionId.create();
        SessionId a2 = SessionId.create();
        SessionId b1 = SessionId.create();
        store.save(new Session(a1, "alice", 0, Long.MAX_VALUE));
        store.save(new Session(a2, "alice", 0, Long.MAX_VALUE));
        store.save(new Session(b1, "bob", 0, Long.MAX_VALUE));

        store.deleteByUser("alice");

        assertNull(store.find(a1));
        assertNull(store.find(a2));
        assertNotNull(store.find(b1), "bob's session survives alice's revocation");
    }
}
