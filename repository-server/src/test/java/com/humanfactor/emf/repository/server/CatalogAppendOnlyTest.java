package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

/**
 * A catalog namespace points at one metamodel, and keeps pointing at it.
 *
 * <h2>The shape of what was wrong</h2>
 * The catalog's blobs were content-addressed and immutable, so the bytes were never in danger. The
 * {@code nsURI -> hash} <em>pointer</em> was a plain overwrite, reachable by any authenticated caller with no
 * grant, no role and no project — a shared, unversioned, server-wide mutable resource. Repointing
 * {@code http://vellum/lib} changes what every project resolving that namespace validates and renders against,
 * and nothing recorded that anyone had decided this was allowed.
 *
 * <h2>Why append-only rather than a permission</h2>
 * The obvious repair is an authorization model — operator-only writes, or first-publisher-owns-the-namespace.
 * Both are defensible and both are bigger: they need a subject kind the ACL does not have, or a node-level role
 * the guarded service cannot see. Append-only is a <b>data-model</b> answer to what presented as an
 * authorization question, and it is smaller and stronger: nobody repoints a namespace, not even by accident,
 * and a metamodel that genuinely differs takes a new namespace — which is what EMF's own conventions already
 * expect. Republishing identical bytes stays idempotent, because the address is the same and nothing moves.
 *
 * <p>The operator override exists so a correction is possible at all. It is deliberately narrow: an unconfigured
 * server has no operators and is strictly append-only, so that is the behaviour to reason about first.
 */
class CatalogAppendOnlyTest {

    private static final String NS = "http://vellum/lib";
    private static final byte[] ECORE = "<ecore:EPackage nsURI='http://vellum/lib'/>".getBytes(StandardCharsets.UTF_8);
    private static final byte[] REVISED = "<ecore:EPackage nsURI='http://vellum/lib' v='2'/>"
            .getBytes(StandardCharsets.UTF_8);

    private SessionManager sessions;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("root", "pw");
        sessions = new SessionManager(users);
        secured = new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()),
                sessions, new AclAuthorizationStrategy());
    }

    private SessionId login(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    /** Publishing a namespace that is free works, and republishing the same bytes is idempotent. */
    @Test
    void publishingIsIdempotentForIdenticalBytes() {
        SessionId alice = login("alice");

        String first = secured.putCatalogMetamodel(alice, NS, ECORE);
        String again = secured.putCatalogMetamodel(alice, NS, ECORE);

        assertEquals(first, again, "the same bytes must publish to the same address without being refused");
        assertArrayEquals(ECORE, secured.catalogMetamodel(alice, NS).orElse(null));
    }

    /**
     * A different metamodel under a namespace that already has one is refused — for the publisher too.
     *
     * <p>Alice published it and still cannot repoint it. That is the point of choosing append-only over
     * first-publisher-owns: the rule is a property of the namespace, not a race to claim one.
     */
    @Test
    void repointingANamespaceIsRefusedEvenForThePublisher() {
        SessionId alice = login("alice");
        secured.putCatalogMetamodel(alice, NS, ECORE);

        AccessDeniedException denied = assertThrows(AccessDeniedException.class,
                () -> secured.putCatalogMetamodel(alice, NS, REVISED),
                "a namespace pointer must not move under a caller who merely has a session");
        assertTrue(denied.getMessage().contains("append-only"), denied.getMessage());

        assertArrayEquals(ECORE, secured.catalogMetamodel(alice, NS).orElse(null),
                "the refusal must leave the catalog exactly as it was — a refusal that half-happened is not one");
    }

    /** A configured operator can repoint, which is the correction path the rule would otherwise remove. */
    @Test
    void aCatalogOperatorCanRepointANamespace() {
        SessionId alice = login("alice");
        secured.putCatalogMetamodel(alice, NS, ECORE);
        secured.withCatalogOperators(Set.of("root"));

        String moved = secured.putCatalogMetamodel(login("root"), NS, REVISED);

        assertArrayEquals(REVISED, secured.catalogMetamodel(alice, NS).orElse(null),
                "an operator override that does not override is not an override");
        assertEquals(moved, secured.catalogMetamodelHash(alice, NS).orElse(null));
    }

    /**
     * ...and being an operator is not being everyone: the default set is empty.
     *
     * <p>The control for the case above. An override implemented as "anyone may" would satisfy that test
     * perfectly and leave the catalog exactly as unprotected as it was.
     */
    @Test
    void anUnconfiguredServerHasNoCatalogOperators() {
        SessionId alice = login("alice");
        secured.putCatalogMetamodel(alice, NS, ECORE);

        assertThrows(AccessDeniedException.class, () -> secured.putCatalogMetamodel(login("root"), NS, REVISED),
                "root is only an operator where a deployment says so, and this one has not");
    }
}
