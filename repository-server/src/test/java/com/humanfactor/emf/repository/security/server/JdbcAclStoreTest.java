package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Action;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The shared, database-backed ACL (spec §10, §14.7): two {@link AclAuthorizationStrategy} instances standing
 * in for two nodes point at one {@link JdbcAclStore}, so a grant made on one node is authoritative on the
 * other — closing the gap a node-local {@link InMemoryAclStore} would leave. Verifies grant, the rank/satisfies
 * rules over durable storage, owner-grant, revoke, and replacement.
 */
class JdbcAclStoreTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String P = "proj";

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:acl-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    private static Session sessionFor(String user) {
        return new Session(SessionId.create(), user, 0, Long.MAX_VALUE);
    }

    @Test
    void aGrantOnOneNodeAuthorizesOnAnother() {
        AclAuthorizationStrategy nodeA = new AclAuthorizationStrategy(new JdbcAclStore(ds));
        AclAuthorizationStrategy nodeB = new AclAuthorizationStrategy(new JdbcAclStore(ds)); // same datasource

        nodeA.grant(P, "w", Role.WRITER); // granted on node A
        Session w = sessionFor("w");

        // Node B honors the grant from the shared store — and the rank rules apply exactly as in memory.
        assertDoesNotThrow(() -> nodeB.authorize(w, P, Action.WRITE));
        assertDoesNotThrow(() -> nodeB.authorize(w, P, Action.READ)); // cumulative
        assertThrows(AccessDeniedException.class, () -> nodeB.authorize(w, P, Action.ADMINISTER));
        assertEquals(Role.WRITER, nodeB.roleOf(P, "w"));
    }

    @Test
    void ownerGrantIsAdminFleetWide() {
        AclAuthorizationStrategy nodeA = new AclAuthorizationStrategy(new JdbcAclStore(ds));
        AclAuthorizationStrategy nodeB = new AclAuthorizationStrategy(new JdbcAclStore(ds));

        nodeA.grantOwner(P, "owner"); // sharing a project on node A
        Session owner = sessionFor("owner");
        assertDoesNotThrow(() -> nodeB.authorize(owner, P, Action.READ));
        assertDoesNotThrow(() -> nodeB.authorize(owner, P, Action.WRITE));
        assertDoesNotThrow(() -> nodeB.authorize(owner, P, Action.ADMINISTER));
    }

    @Test
    void aReplacedGrantTakesTheLatestRoleAndRevokeRemovesIt() {
        JdbcAclStore store = new JdbcAclStore(ds);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy(store);

        acl.grant(P, "u", Role.READER);
        acl.grant(P, "u", Role.ADMIN); // upsert replaces, not duplicates (primary key is project+user)
        assertEquals(Role.ADMIN, acl.roleOf(P, "u"));
        assertDoesNotThrow(() -> acl.authorize(sessionFor("u"), P, Action.ADMINISTER));

        acl.revoke(P, "u");
        assertNull(acl.roleOf(P, "u"));
        assertThrows(AccessDeniedException.class, () -> acl.authorize(sessionFor("u"), P, Action.READ));
        assertDoesNotThrow(() -> acl.revoke(P, "u")); // revoking an absent grant is a no-op
    }

    @Test
    void unknownUserHasNoRoleAndIsDenied() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy(new JdbcAclStore(ds));
        assertNull(acl.roleOf(P, "stranger"));
        assertThrows(AccessDeniedException.class, () -> acl.authorize(sessionFor("stranger"), P, Action.READ));
    }
}
