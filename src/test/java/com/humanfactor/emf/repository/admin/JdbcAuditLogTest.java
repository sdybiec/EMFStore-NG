package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.audit.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.JdbcAuditLog;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared, database-backed audit log (spec §13.5, §14.7): two {@link JdbcAuditLog} instances standing in
 * for two nodes point at one datasource, so an action recorded on one node is visible from the other and the
 * trail survives a restart — closing the gap a node-local {@link InMemoryAuditLog} would leave. Verifies
 * fleet-wide visibility, a stable total order, durability across a reconnect, and the bounded newest-first read.
 */
class JdbcAuditLogTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource ds;

    @BeforeEach
    void setUp() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:audit-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void anEventRecordedOnOneNodeIsVisibleOnAnotherInOrder() {
        JdbcAuditLog nodeA = new JdbcAuditLog(ds);
        JdbcAuditLog nodeB = new JdbcAuditLog(ds); // same datasource

        nodeA.record(new AuditEvent("alice", 1_000, "node-drain", "<node>", ""));
        nodeB.record(new AuditEvent("bob", 2_000, "tenant-suspend", "acme", ""));
        nodeA.record(new AuditEvent("alice", 3_000, "acl-grant", "lib", "carol=WRITER"));

        // Both nodes see the whole fleet's trail, in the one insertion order (by the DB sequence).
        List<AuditEvent> fromB = nodeB.events();
        assertEquals(3, fromB.size());
        assertEquals("node-drain", fromB.get(0).action());
        assertEquals("tenant-suspend", fromB.get(1).action());
        assertEquals("acl-grant", fromB.get(2).action());
        assertEquals(nodeA.events(), fromB); // identical view fleet-wide
    }

    @Test
    void theTrailSurvivesaReconnect() {
        new JdbcAuditLog(ds).record(new AuditEvent("alice", 1_000, "store-backup", "<store>", "archive export"));
        // A fresh instance (a restarted node) still sees the persisted event — CREATE TABLE IF NOT EXISTS.
        JdbcAuditLog restarted = new JdbcAuditLog(ds);
        assertEquals(1, restarted.events().size());
        assertEquals("store-backup", restarted.events().get(0).action());
    }

    @Test
    void recentReturnsTheLastEventsNewestFirst() {
        JdbcAuditLog log = new JdbcAuditLog(ds);
        for (int i = 0; i < 5; i++) {
            log.record(new AuditEvent("op", i, "quota-reconcile", "identity:u" + i, ""));
        }
        List<AuditEvent> recent = log.recent(2);
        assertEquals(2, recent.size());
        assertEquals("identity:u4", recent.get(0).target()); // newest first
        assertEquals("identity:u3", recent.get(1).target());
        assertEquals(5, log.recent(100).size()); // limit beyond size returns all
        assertTrue(log.recent(0).isEmpty());
    }
}
