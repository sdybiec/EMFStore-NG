package com.humanfactor.emf.repository.admin.event;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JdbcAdminEventBus} against H2 (design note admin-operator-ui, fleet-wide push): an event
 * published on one "node" reaches a subscriber on another node's bus over the shared table, a bus started
 * later tails only new events, and the retention window prunes old rows.
 */
class JdbcAdminEventBusTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource sharedDb() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:admin-events-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    @Test
    void anEventPublishedOnOneNodeReachesAnother() throws Exception {
        JdbcDataSource ds = sharedDb();
        try (JdbcAdminEventBus nodeA = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis);
             JdbcAdminEventBus nodeB = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis)) {

            CopyOnWriteArrayList<AdminEvent> onB = new CopyOnWriteArrayList<>();
            CountDownLatch got = new CountDownLatch(1);
            nodeB.subscribe(e -> { onB.add(e); got.countDown(); });

            nodeA.publish(new AdminEvent("tenant", "suspend", "acme")); // action taken on node A

            assertTrue(got.await(5, TimeUnit.SECONDS), "node B did not receive node A's event");
            assertEquals("suspend", onB.get(0).action());
            assertEquals("acme", onB.get(0).target());
        }
    }

    @Test
    void aBusStartedLaterTailsOnlyNewEvents() throws Exception {
        JdbcDataSource ds = sharedDb();
        try (JdbcAdminEventBus first = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis)) {
            first.publish(new AdminEvent("node", "drain", "<node>")); // an event before the late node starts

            // A node that joins later starts at the current max seq — it must not replay history.
            try (JdbcAdminEventBus late = new JdbcAdminEventBus(ds, 15, 0, System::currentTimeMillis)) {
                CopyOnWriteArrayList<AdminEvent> seen = new CopyOnWriteArrayList<>();
                CountDownLatch got = new CountDownLatch(1);
                late.subscribe(e -> { seen.add(e); got.countDown(); });

                first.publish(new AdminEvent("job", "cancel", "j1")); // a NEW event after late joined
                assertTrue(got.await(5, TimeUnit.SECONDS));
                // Only the new event, never the pre-existing drain.
                assertEquals(1, seen.size());
                assertEquals("cancel", seen.get(0).action());
            }
        }
    }

    @Test
    void retentionPrunesOldRows() throws Exception {
        JdbcDataSource ds = sharedDb();
        AtomicLong now = new AtomicLong(0);
        // No auto-poll influence: drive tail() by hand with a controlled clock.
        try (JdbcAdminEventBus bus = new JdbcAdminEventBus(ds, 3_600_000, 1_000, now::get)) {
            bus.publish(new AdminEvent("tenant", "delete", "acme")); // created_at = 0
            assertEquals(1, rowCount(ds));

            now.set(2_000);   // 2s later; retention is 1s
            bus.tail();       // tail prunes rows older than now - retention = 1000
            assertEquals(0, rowCount(ds), "the old event was pruned");
        }
    }

    private int rowCount(JdbcDataSource ds) throws Exception {
        try (Connection c = ds.getConnection(); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM admin_events")) {
            rs.next();
            return rs.getInt(1);
        }
    }
}
