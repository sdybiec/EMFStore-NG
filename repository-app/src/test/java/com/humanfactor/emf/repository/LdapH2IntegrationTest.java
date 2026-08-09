package com.humanfactor.emf.repository;

import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.server.JndiDirectoryBinder;
import com.humanfactor.emf.repository.security.server.LdapAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A real integration test for the production authentication + persistence stack (spec §10,
 * §12): {@link LdapAuthenticationStrategy} authenticates over the wire against an embedded
 * LDAP server (UnboundID {@link InMemoryDirectoryServer}) through the JDK-JNDI
 * {@link JndiDirectoryBinder}, while the repository persists to an embedded H2 database via
 * {@link JdbcPersistenceProvider}. Unlike the unit tests (which fake the directory and use an
 * in-memory store), this exercises the actual JNDI bind and actual SQL round trips.
 */
class LdapH2IntegrationTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String BASE_DN = "dc=example,dc=com";
    private static final String DN_PATTERN = "uid={0},ou=people,dc=example,dc=com";
    private static final String P = "proj";

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private InMemoryDirectoryServer ldap;
    private String ldapUrl;
    private JdbcDataSource dataSource;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryDirectoryServerConfig config = new InMemoryDirectoryServerConfig(BASE_DN);
        config.setSchema(null); // relax schema so test entries load without a full schema set
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPConfig("test", 0)); // ephemeral port
        ldap = new InMemoryDirectoryServer(config);
        ldap.startListening();
        ldapUrl = "ldap://localhost:" + ldap.getListenPort();

        ldap.add("dn: " + BASE_DN, "objectClass: top", "objectClass: domain", "dc: example");
        ldap.add("dn: ou=people," + BASE_DN, "objectClass: top", "objectClass: organizationalUnit", "ou: people");
        addUser("alice", "s3cret-alice");
        addUser("bob", "s3cret-bob");

        dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:repository-ldap-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @AfterEach
    void tearDown() {
        if (ldap != null) {
            ldap.shutDown(true);
        }
    }

    private void addUser(String uid, String password) throws Exception {
        ldap.add("dn: uid=" + uid + ",ou=people," + BASE_DN,
                "objectClass: top", "objectClass: person",
                "objectClass: organizationalPerson", "objectClass: inetOrgPerson",
                "uid: " + uid, "cn: " + uid, "sn: " + uid, "userPassword: " + password);
    }

    private SessionId login(SessionManager sessions, String user, String password) {
        return sessions.login(new Credentials(user, password)).id();
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    @Test
    void ldapAuthenticatedSessionSharesAndCommitsPersistedInH2() {
        SessionManager sessions = new SessionManager(
                new LdapAuthenticationStrategy(DN_PATTERN, new JndiDirectoryBinder(ldapUrl)));
        RepositoryService rs = new RepositoryService(new JdbcPersistenceProvider(dataSource));
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        // Real LDAP bind → live session; then share + commit, all persisted to H2.
        SessionId alice = login(sessions, "alice", "s3cret-alice");
        Version root = secured.share(alice, P, initial(), log);
        Version v1 = secured.commit(alice, P, Branch.DEFAULT, root.id(),
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);
        assertNotNull(v1);
        assertEquals("EMF", secured.checkout(alice, P).project().element(book).getAttribute("title"));

        // Reopen a fresh engine over the SAME H2 database: the committed state was durably stored.
        VersioningEngine reopened = new VersioningEngine(new JdbcPersistenceProvider(dataSource));
        assertEquals("EMF", reopened.resolve(P, v1.id()).element(book).getAttribute("title"));
        assertEquals(List.of("v0", "v1"),
                reopened.history(P, Branch.DEFAULT).stream().map(v -> v.id().value()).toList());
    }

    @Test
    void wrongPasswordIsRejectedByTheRealDirectory() {
        SessionManager sessions = new SessionManager(
                new LdapAuthenticationStrategy(DN_PATTERN, new JndiDirectoryBinder(ldapUrl)));
        // The embedded server actually rejects the simple bind.
        assertThrows(AuthenticationException.class,
                () -> sessions.login(new Credentials("alice", "wrong-password")));
    }

    @Test
    void emptyPasswordNeverBindsEvenAgainstARealServer() {
        SessionManager sessions = new SessionManager(
                new LdapAuthenticationStrategy(DN_PATTERN, new JndiDirectoryBinder(ldapUrl)));
        // Guarded before the wire: a real server might treat an empty password as an anonymous bind.
        assertThrows(AuthenticationException.class,
                () -> sessions.login(new Credentials("alice", "")));
    }

    @Test
    void authorizationIsEnforcedOverTheLdapAuthenticatedStack() {
        SessionManager sessions = new SessionManager(
                new LdapAuthenticationStrategy(DN_PATTERN, new JndiDirectoryBinder(ldapUrl)));
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        RepositoryService rs = new RepositoryService(new JdbcPersistenceProvider(dataSource));
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, acl);

        SessionId alice = login(sessions, "alice", "s3cret-alice");
        SessionId bob = login(sessions, "bob", "s3cret-bob"); // real LDAP-authenticated, but no grant yet
        secured.share(alice, P, initial(), log);

        // Authenticated ≠ authorized: bob cannot read alice's project until granted.
        assertThrows(AccessDeniedException.class, () -> secured.checkout(bob, P));

        secured.grantAccess(alice, P, "bob", Role.WRITER);
        VersionId base = secured.headOf(bob, P, Branch.DEFAULT);
        Version committed = secured.commit(bob, P, Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "shared")), log), log);
        assertEquals("shared", secured.checkoutVersion(bob, P, committed.id()).project()
                .element(book).getAttribute("title"));
    }
}
