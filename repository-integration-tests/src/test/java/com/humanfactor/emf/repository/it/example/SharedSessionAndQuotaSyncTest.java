package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.server.JdbcSessionStore;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.security.SessionStore;
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.commit.JdbcCommitCoordinator;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's stateless-fleet story (spec §13.2, §14.7): two secured server nodes serve the Gutenberg
 * library over a shared database and also share the two pieces of per-user state a load-balanced fleet must
 * not keep in a single node's memory — <b>sessions</b> (a {@link JdbcSessionStore}) and the <b>per-identity
 * commit quota</b> (a {@link JdbcIdentityQuota}). So a user logs in once and is authenticated on any node,
 * and a user's commit budget is enforced across the whole cluster — they can't dodge it by hitting a
 * different node.
 *
 * <p>Two {@link SecuredRepositoryService}s stand in for the nodes; they share one H2 database (persistence +
 * commit coordinator), one session store, and one identity budget, with the ACL held in a shared strategy.
 */
class SharedSessionAndQuotaSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private SessionManager sessionsA;
    private SessionManager sessionsB;
    private SecuredRepositoryService nodeA;
    private SecuredRepositoryService nodeB;

    @BeforeEach
    void twoSecuredNodesSharingSessionsAndQuota() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-fleet-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionStore sessions = new JdbcSessionStore(ds);       // sessions live in the shared DB
        sessionsA = new SessionManager(users, sessions);
        sessionsB = new SessionManager(users, sessions);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy(); // one shared ACL for the fleet

        nodeA = securedNode(ds, sessionsA, acl);
        nodeB = securedNode(ds, sessionsB, acl);
    }

    private SecuredRepositoryService securedNode(JdbcDataSource ds, SessionManager sessions, AclAuthorizationStrategy acl) {
        RepositoryService rs = new RepositoryService(new JdbcPersistenceProvider(ds))
                .withCommitCoordinator(new JdbcCommitCoordinator(ds));
        return new SecuredRepositoryService(rs, sessions, acl)
                .withIdentityQuota(JdbcIdentityQuota.ofMaxCommits(ds, 2)); // one shared per-identity budget
    }

    @Test
    void aSessionOpenedOnOneNodeAuthorizesWorkOnAnotherAndLogoutClearsEverywhere() {
        Session session = sessionsA.login(new Credentials("alice", "pw")); // logs in via node A

        // Node A shares the library (alice becomes owner in the shared ACL); node B commits with the SAME
        // session — it resolves out of the shared store, so the login travels across the fleet.
        Version v0 = nodeA.share(session.id(), PROJECT, library(), log);
        nodeB.commit(session.id(), PROJECT, Branch.DEFAULT, v0.id(), retitle("edited on node B"), log);

        // And node A sees node B's commit (shared persistence).
        assertEquals("edited on node B",
                nodeA.checkout(session.id(), PROJECT).project().element(book).getAttribute("title"));

        // Logging out on node B invalidates the session everywhere — node A refuses it.
        sessionsB.logout(session.id());
        assertThrows(AuthenticationException.class, () -> nodeA.checkout(session.id(), PROJECT));
    }

    @Test
    void aPerIdentityCommitQuotaIsEnforcedAcrossTheFleet() {
        Session session = sessionsA.login(new Credentials("alice", "pw"));

        Version v0 = nodeA.share(session.id(), PROJECT, library(), log); // share doesn't spend the commit budget
        Version v1 = nodeA.commit(session.id(), PROJECT, Branch.DEFAULT, v0.id(), retitle("commit 1"), log); // 1/2
        Version v2 = nodeB.commit(session.id(), PROJECT, Branch.DEFAULT, v1.id(), retitle("commit 2"), log); // 2/2, other node

        // The third commit exhausts alice's shared budget — refused regardless of which node she reaches.
        assertThrows(IdentityQuotaExceededException.class,
                () -> nodeA.commit(session.id(), PROJECT, Branch.DEFAULT, v2.id(), retitle("commit 3"), log));

        // Confirmed usage is two commits, fleet-wide (readable from either node's view of the shared budget).
        assertEquals(2, nodeA.quotaUsage(session.id()).commits());
        assertEquals(2, nodeB.quotaUsage(session.id()).commits());
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
