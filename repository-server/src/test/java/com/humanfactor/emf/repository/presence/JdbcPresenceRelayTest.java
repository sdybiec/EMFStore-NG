package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

/**
 * Exercises {@link JdbcPresenceRelay} against H2 (design note {@code presence-websocket-channel.md}, fleet fan-out): a
 * presence update published on one "node" reaches a subscriber on another node's relay over the shared table, a relay
 * started later tails only new updates, both PRESENT and ABSENT survive the round trip, and the retention window prunes
 * old rows. The exact shape of {@code JdbcAdminEventBusTest}, one channel over.
 */
class JdbcPresenceRelayTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource sharedDb() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:presence-relay-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
        return ds;
    }

    private static PresencePeer peer(String user, String node) {
        return new PresencePeer(user, node, Instant.EPOCH);
    }

    @Test
    void anUpdatePublishedOnOneNodeReachesAnother() throws Exception {
        JdbcDataSource ds = sharedDb();
        try (JdbcPresenceRelay nodeA = new JdbcPresenceRelay(ds, 15, 0, System::currentTimeMillis);
             JdbcPresenceRelay nodeB = new JdbcPresenceRelay(ds, 15, 0, System::currentTimeMillis)) {

            CopyOnWriteArrayList<PresenceUpdate> onB = new CopyOnWriteArrayList<>();
            CountDownLatch got = new CountDownLatch(1);
            nodeB.subscribe(u -> { onB.add(u); got.countDown(); });

            nodeA.publish(PresenceUpdate.present("A", "P", peer("ana", "na")));

            assertTrue(got.await(5, TimeUnit.SECONDS), "node B did not receive node A's update");
            PresenceUpdate u = onB.get(0);
            assertEquals(PresenceUpdate.Kind.PRESENT, u.kind());
            assertEquals("A", u.origin());
            assertEquals("ana", u.username());
            assertEquals("na", u.structureNode());
            assertEquals(Instant.EPOCH, u.since());
        }
    }

    @Test
    void anAbsentUpdateSurvivesTheRoundTripWithNullFields() throws Exception {
        JdbcDataSource ds = sharedDb();
        try (JdbcPresenceRelay node = new JdbcPresenceRelay(ds, 15, 0, System::currentTimeMillis)) {
            CopyOnWriteArrayList<PresenceUpdate> seen = new CopyOnWriteArrayList<>();
            CountDownLatch got = new CountDownLatch(1);
            node.subscribe(u -> { seen.add(u); got.countDown(); });

            node.publish(PresenceUpdate.absent("A", "P", "ana"));

            assertTrue(got.await(5, TimeUnit.SECONDS));
            PresenceUpdate u = seen.get(0);
            assertEquals(PresenceUpdate.Kind.ABSENT, u.kind());
            assertEquals("ana", u.username());
            assertNull(u.structureNode(), "an ABSENT update carries no node");
            assertNull(u.since(), "an ABSENT update carries no since");
        }
    }

    @Test
    void aRelayStartedLaterTailsOnlyNewUpdates() throws Exception {
        JdbcDataSource ds = sharedDb();
        try (JdbcPresenceRelay first = new JdbcPresenceRelay(ds, 15, 0, System::currentTimeMillis)) {
            first.publish(PresenceUpdate.present("A", "P", peer("old", "n0"))); // before the late node starts

            try (JdbcPresenceRelay late = new JdbcPresenceRelay(ds, 15, 0, System::currentTimeMillis)) {
                CopyOnWriteArrayList<PresenceUpdate> seen = new CopyOnWriteArrayList<>();
                CountDownLatch got = new CountDownLatch(1);
                late.subscribe(u -> { seen.add(u); got.countDown(); });

                first.publish(PresenceUpdate.present("A", "P", peer("new", "n1"))); // a NEW update after late joined
                assertTrue(got.await(5, TimeUnit.SECONDS));
                assertEquals(1, seen.size(), "the late relay must not replay history");
                assertEquals("new", seen.get(0).username());
            }
        }
    }

    @Test
    void retentionPrunesOldRows() throws Exception {
        JdbcDataSource ds = sharedDb();
        AtomicLong now = new AtomicLong(0);
        // No auto-poll influence: drive tail() by hand with a controlled clock.
        try (JdbcPresenceRelay relay = new JdbcPresenceRelay(ds, 3_600_000, 1_000, now::get)) {
            relay.publish(PresenceUpdate.present("A", "P", peer("ana", "na"))); // created_at = 0
            assertEquals(1, rowCount(ds));

            now.set(2_000); // older than the 1s retention window
            relay.tail();   // tails + prunes
            assertEquals(0, rowCount(ds), "rows past the retention window are pruned");
        }
    }

    private static int rowCount(JdbcDataSource ds) throws Exception {
        try (Connection c = ds.getConnection();
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM presence_updates")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }
}
