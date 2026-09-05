package com.humanfactor.emf.repository.server.tag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.version.VersionId;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@link JdbcTagStore} against the shared contract, plus the two properties that are the reason it exists and
 * that the in-heap store cannot have: a tag outlives the store that wrote it, and another node sees it.
 *
 * <p>Both are asserted through a <em>second</em> store over the same datasource, which is what a restart and
 * what a second node both look like from here — the same standing-in-for-two-nodes shape
 * {@code JdbcAuditLogTest} uses.
 */
class JdbcTagStoreConformanceTest extends TagStoreContract {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:tags-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Override
    protected TagStore store() {
        return new JdbcTagStore(ds);
    }

    @Test
    void aTagOutlivesTheStoreThatWroteIt() {
        new JdbcTagStore(ds).tag("P", "v1.0", VersionId.of("v7"));

        // A fresh store over the same backing: the restart the in-heap map could not survive.
        assertEquals(Map.of("v1.0", VersionId.of("v7")), new JdbcTagStore(ds).tags("P"),
                "a tag an author created must still be there after the node that took the call bounces");
    }

    @Test
    void aTagTakenOnOneNodeIsVisibleOnAnother() {
        TagStore nodeA = new JdbcTagStore(ds);
        TagStore nodeB = new JdbcTagStore(ds);

        nodeA.tag("P", "release", VersionId.of("v3"));

        assertEquals(Map.of("release", VersionId.of("v3")), nodeB.tags("P"),
                "with the in-heap map a tag was invisible to every node but the one that served the call");

        nodeB.tag("P", "release", VersionId.of("v4")); // the move must cross too, not insert a second row
        assertEquals(Map.of("release", VersionId.of("v4")), nodeA.tags("P"));
    }

    @Test
    void removingATagOnOneNodeRemovesItEverywhere() {
        TagStore nodeA = new JdbcTagStore(ds);
        TagStore nodeB = new JdbcTagStore(ds);
        nodeA.tag("P", "release", VersionId.of("v3"));

        assertTrue(nodeB.removeTag("P", "release"));

        assertEquals(Map.of(), nodeA.tags("P"));
    }
}
