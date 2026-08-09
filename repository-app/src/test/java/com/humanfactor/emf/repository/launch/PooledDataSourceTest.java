package com.humanfactor.emf.repository.launch;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The launcher's dependency-free connection pool ({@link PooledDataSource}): a returned connection goes back to
 * the pool (not closed) and is reused with a clean state, the pool is bounded and blocks/times out when
 * exhausted, and closing it releases idle connections. Backed by an H2 datasource as the physical factory.
 */
class PooledDataSourceTest {

    private static final AtomicInteger DB = new AtomicInteger();

    private JdbcDataSource factory;

    @BeforeEach
    void setUp() {
        factory = new JdbcDataSource();
        factory.setURL("jdbc:h2:mem:pool-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void aReturnedConnectionIsPooledAndReused() throws SQLException {
        try (PooledDataSource pool = new PooledDataSource(factory, 4, 1_000)) {
            Connection c1 = pool.getConnection();
            assertEquals(1, pool.leased());
            assertTrue(c1.isValid(1));
            c1.close(); // returns to the pool rather than physically closing
            assertEquals(0, pool.leased());
            assertEquals(1, pool.idleCount());

            Connection c2 = pool.getConnection(); // reuses the idle physical connection — no growth
            assertEquals(1, pool.leased());
            assertEquals(0, pool.idleCount());
            c2.close();
        }
    }

    @Test
    void aReturnedConnectionIsResetToaCleanState() throws SQLException {
        try (PooledDataSource pool = new PooledDataSource(factory, 2, 1_000)) {
            Connection c1 = pool.getConnection();
            c1.setAutoCommit(false); // borrower dirties the connection and does not restore it
            c1.createStatement().execute("CREATE TABLE t (x INT)");
            c1.close(); // pool must roll back the open transaction and restore autoCommit

            Connection c2 = pool.getConnection();
            assertTrue(c2.getAutoCommit(), "a reused connection must come back with autoCommit restored");
            c2.close();
        }
    }

    @Test
    void theHandleIsUnusableAfterReturnAndReportsClosed() throws SQLException {
        try (PooledDataSource pool = new PooledDataSource(factory, 2, 1_000)) {
            Connection c = pool.getConnection();
            c.close();
            assertTrue(c.isClosed());
            assertThrows(SQLException.class, c::createStatement); // returned to the pool — no longer usable
        }
    }

    @Test
    void aBorrowBlocksThenTimesOutWhenThePoolIsExhausted() throws SQLException {
        try (PooledDataSource pool = new PooledDataSource(factory, 1, 200)) {
            Connection held = pool.getConnection(); // the only slot
            long start = System.currentTimeMillis();
            SQLException timeout = assertThrows(SQLException.class, pool::getConnection);
            long waited = System.currentTimeMillis() - start;
            assertTrue(timeout.getMessage().contains("timed out"));
            assertTrue(waited >= 180, "the borrow should have blocked for roughly the timeout, waited " + waited);
            held.close();
            pool.getConnection().close(); // the freed slot is immediately reusable
        }
    }

    @Test
    void aWaitingBorrowSucceedsWhenaConnectionIsReturned() throws Exception {
        try (PooledDataSource pool = new PooledDataSource(factory, 1, 2_000)) {
            Connection held = pool.getConnection();
            AtomicInteger got = new AtomicInteger();
            Thread waiter = new Thread(() -> {
                try (Connection c = pool.getConnection()) {
                    got.set(c.isValid(1) ? 1 : -1);
                } catch (SQLException e) {
                    got.set(-2);
                }
            });
            waiter.start();
            Thread.sleep(100);       // let the waiter block on the exhausted pool
            held.close();            // hand the slot back — the waiter should wake and claim it
            waiter.join(2_000);
            assertEquals(1, got.get(), "the blocked borrow must succeed once a connection is returned");
        }
    }

    @Test
    void closingThePoolReleasesIdleConnectionsAndRefusesNewBorrows() throws SQLException {
        PooledDataSource pool = new PooledDataSource(factory, 2, 1_000);
        pool.getConnection().close(); // one idle connection now in the pool
        assertEquals(1, pool.idleCount());

        pool.close();
        assertEquals(0, pool.idleCount());
        assertThrows(SQLException.class, pool::getConnection); // a closed pool hands out nothing
    }

    @Test
    void getConnectionWithCredentialsIsUnsupported() {
        try (PooledDataSource pool = new PooledDataSource(factory, 1, 1_000)) {
            assertThrows(UnsupportedOperationException.class, () -> pool.getConnection("u", "p"));
        }
    }
}
