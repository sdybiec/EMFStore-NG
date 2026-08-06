package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.job.JdbcJobStore;
import com.humanfactor.emf.repository.admin.job.Job;
import com.humanfactor.emf.repository.admin.job.JobStatus;
import com.humanfactor.emf.repository.admin.job.JobStore;
import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link JdbcJobStore} against H2 (production-readiness PROD-11): the atomic claim lease that lets a
 * campaign coordinate across a fleet, checkpoint durability that survives a "restart" (a fresh store over the
 * same datasource), lease-expiry takeover, and terminal release.
 */
class JdbcJobStoreTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private JdbcDataSource ds;

    @BeforeEach
    void freshDatabase() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:jobs-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    @Test
    void onlyOneNodeClaimsaJob() {
        JobStore store = new JdbcJobStore(ds);
        store.create(Job.pending("j1", "reencode", "t", 10));

        assertTrue(store.claim("j1", "nodeA", 30_000, 1000));
        assertFalse(store.claim("j1", "nodeB", 30_000, 1000), "nodeB must lose a live lease");
        assertEquals("nodeA", store.find("j1").owner());
    }

    @Test
    void checkpointsSurviveaRestart() {
        new JdbcJobStore(ds).create(Job.pending("j2", "reencode", "t", 10));
        JobStore first = new JdbcJobStore(ds);
        first.claim("j2", "nodeA", 30_000, 1000);
        first.checkpoint("j2", "nodeA", 4, 30_000, 1000);

        // "Restart": a brand-new store over the same datasource still sees the checkpoint.
        JobStore afterRestart = new JdbcJobStore(ds);
        assertEquals(4, afterRestart.find("j2").completed());
        assertEquals(JobStatus.RUNNING, afterRestart.find("j2").status());
    }

    @Test
    void anExpiredLeaseCanBeTakenOver() {
        JobStore store = new JdbcJobStore(ds);
        store.create(Job.pending("j3", "reencode", "t", 10));
        store.claim("j3", "nodeA", 30_000, 1000); // expires at 31000

        assertFalse(store.claim("j3", "nodeB", 30_000, 20_000), "still live at 20000");
        assertTrue(store.claim("j3", "nodeB", 30_000, 40_000), "expired by 40000 → nodeB takes over");
        assertEquals("nodeB", store.find("j3").owner());
    }

    @Test
    void aCheckpointWithaLostLeaseIsIgnored() {
        JobStore store = new JdbcJobStore(ds);
        store.create(Job.pending("j4", "reencode", "t", 10));
        store.claim("j4", "nodeA", 30_000, 1000);
        store.claim("j4", "nodeB", 30_000, 40_000); // nodeB takes over after expiry

        store.checkpoint("j4", "nodeA", 7, 30_000, 41_000); // nodeA no longer owns → no-op
        assertEquals(0, store.find("j4").completed());
        assertEquals("nodeB", store.find("j4").owner());
    }

    @Test
    void finishReleasesTheLeaseAndIsTerminal() {
        JobStore store = new JdbcJobStore(ds);
        store.create(Job.pending("j5", "reencode", "t", 10));
        store.claim("j5", "nodeA", 30_000, 1000);
        store.finish("j5", JobStatus.COMPLETED, "done");

        Job job = store.find("j5");
        assertEquals(JobStatus.COMPLETED, job.status());
        assertNull(job.owner());
        assertFalse(store.claim("j5", "nodeA", 30_000, 2000), "a terminal job is not claimable");
    }

    @Test
    void cancelIsObservableAndDurable() {
        JobStore store = new JdbcJobStore(ds);
        store.create(Job.pending("j6", "reencode", "t", 10));
        store.claim("j6", "nodeA", 30_000, 1000);
        store.requestCancel("j6");
        assertTrue(store.find("j6").cancelRequested());
    }
}
