package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.StoredCredential;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared, database-backed credential store (spec §10, §14.7; ADR&nbsp;0003): two {@link JdbcCredentialStore}
 * instances standing in for two nodes point at one database, so a user provisioned on one node authenticates on
 * the other — the fleet property a node-local store would miss. Also covers the upsert and removal semantics.
 */
class JdbcCredentialStoreTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:cred-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void aUserProvisionedOnOneNodeResolvesOnAnother() {
        new JdbcCredentialStore(ds).put(new StoredCredential("alice", "$verifier$1", true));

        StoredCredential seen = new JdbcCredentialStore(ds).find("alice").orElseThrow();
        assertEquals("alice", seen.username());
        assertEquals("$verifier$1", seen.verifier());
        assertTrue(seen.enabled());
    }

    @Test
    void putReplacesTheExistingRow() {
        JdbcCredentialStore store = new JdbcCredentialStore(ds);
        store.put(new StoredCredential("bob", "$old$", true));
        store.put(new StoredCredential("bob", "$new$", false));

        StoredCredential seen = store.find("bob").orElseThrow();
        assertEquals("$new$", seen.verifier());
        assertFalse(seen.enabled());
    }

    @Test
    void removeDeletesTheUserAndFindIsEmptyForUnknowns() {
        JdbcCredentialStore store = new JdbcCredentialStore(ds);
        store.put(new StoredCredential("carol", "$v$", true));
        store.remove("carol");
        assertTrue(store.find("carol").isEmpty());
        assertTrue(store.find("never-existed").isEmpty());
    }
}
