package com.humanfactor.emf.repository.security.server;

import com.humanfactor.emf.repository.security.AclStore;
import com.humanfactor.emf.repository.security.InMemoryAclStore;
import com.humanfactor.emf.repository.security.Role;

import java.nio.file.Path;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Why the local server is launched with a durable {@code VELLUM_DB_URL} (H2 file) rather than in-memory. Sharing a
 * project grants its owner {@code ADMIN}; that grant lives in the server's {@link AclStore}. An in-memory store
 * forgets it when the trial server stops, so a checked-out project can no longer be committed after a restart
 * ("access denied: admin may not WRITE"). A {@link JdbcAclStore} over a file keeps the grant across a restart —
 * modelled here as a fresh store over a new datasource on the same database file.
 */
class JdbcAclStorePersistenceTest {

    private static final String PROJECT = "gutenberg-library";
    private static final String OWNER = "admin";

    @Test
    void anOwnerGrantSurvivesAServerRestartWithADurableStore(@TempDir Path dir) {
        String url = "jdbc:h2:file:" + dir.resolve("acl").toAbsolutePath().toString().replace('\\', '/');

        // Session 1: the server grants the owner ADMIN on share (SecuredRepositoryService.grantOwner).
        AclStore firstRun = new JdbcAclStore(dataSource(url));
        firstRun.put(PROJECT, OWNER, Role.ADMIN);
        assertEquals(Role.ADMIN, firstRun.roleOf(PROJECT, OWNER));

        // Restart: a brand-new store over a new datasource on the SAME file — as a relaunched server would open it.
        AclStore afterRestart = new JdbcAclStore(dataSource(url));
        assertEquals(Role.ADMIN, afterRestart.roleOf(PROJECT, OWNER),
                "the owner grant survived the restart, so WRITE (commit) is still allowed");
    }

    @Test
    void anInMemoryStoreForgetsTheGrantOnRestart_theBugTheDurableStoreFixes() {
        InMemoryAclStore firstRun = new InMemoryAclStore();
        firstRun.put(PROJECT, OWNER, Role.ADMIN);
        assertEquals(Role.ADMIN, firstRun.roleOf(PROJECT, OWNER));

        // A restarted ephemeral server is a fresh in-memory store — the grant is gone, and commit would be denied.
        assertNull(new InMemoryAclStore().roleOf(PROJECT, OWNER),
                "an in-memory server forgets the grant on restart → 'admin may not WRITE'");
    }

    private static JdbcDataSource dataSource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }
}
