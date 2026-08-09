package com.humanfactor.emf.repository.admin.job;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link CampaignRunner} over {@link InMemoryJobStore} (production-readiness PROD-11): checkpointed
 * progress, resume-from-checkpoint across a restart, per-item retry then failure, operator cancel, fleet
 * single-runner via the lease, and audit of the lifecycle.
 */
class CampaignRunnerTest {

    private final AtomicLong clock = new AtomicLong(1000);
    private final InMemoryJobStore store = new InMemoryJobStore();
    private final InMemoryAuditLog audit = new InMemoryAuditLog();

    private CampaignRunner runner(String node) {
        return new CampaignRunner(store, audit, node, clock::get);
    }

    private static List<String> items(int n) {
        List<String> items = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            items.add("item-" + i);
        }
        return items;
    }

    @Test
    void processesEveryItemAndCompletes() {
        store.create(Job.pending("j1", "reencode", "tenant:acme", 5));
        List<String> processed = new ArrayList<>();
        Job result = runner("nodeA").run("j1", items(5), processed::add);

        assertEquals(JobStatus.COMPLETED, result.status());
        assertEquals(5, result.completed());
        assertEquals(items(5), processed);
    }

    @Test
    void resumesFromTheCheckpointAfterANodeDies() {
        store.create(Job.pending("j2", "reencode", "tenant:acme", 5));

        // Simulate nodeA processing 2 items then dying: it claimed and checkpointed, but never finished.
        store.claim("j2", "nodeA", 30_000, clock.get());
        store.checkpoint("j2", "nodeA", 2, 30_000, clock.get());
        assertEquals(2, store.find("j2").completed());

        // nodeA's lease expires; nodeB takes over and resumes from the checkpoint — only items 2..4 run.
        clock.addAndGet(60_000);
        List<String> processed = new ArrayList<>();
        Job result = runner("nodeB").run("j2", items(5), processed::add);

        assertEquals(JobStatus.COMPLETED, result.status());
        assertEquals(List.of("item-2", "item-3", "item-4"), processed);
        assertEquals(5, result.completed());
    }

    @Test
    void retriesaFlakyItemThenSucceeds() {
        store.create(Job.pending("j3", "reencode", "t", 1));
        AtomicInteger attempts = new AtomicInteger();
        Job result = runner("nodeA").withMaxAttempts(3).run("j3", items(1), item -> {
            if (attempts.incrementAndGet() < 3) {
                throw new RuntimeException("transient");
            }
        });
        assertEquals(JobStatus.COMPLETED, result.status());
        assertEquals(3, attempts.get());
    }

    @Test
    void failsAfterExhaustingRetries() {
        store.create(Job.pending("j4", "reencode", "t", 3));
        AtomicInteger attempts = new AtomicInteger();
        Job result = runner("nodeA").withMaxAttempts(2).run("j4", items(3), item -> {
            if (item.equals("item-1")) {
                attempts.incrementAndGet();
                throw new IllegalStateException("permanent");
            }
        });
        assertEquals(JobStatus.FAILED, result.status());
        assertEquals(1, result.completed()); // item-0 done, failed on item-1
        assertEquals(2, attempts.get());     // tried item-1 maxAttempts times
        assertTrue(result.detail().contains("item-1"));
    }

    @Test
    void observesanOperatorCancel() {
        store.create(Job.pending("j5", "reencode", "t", 10));
        AtomicInteger done = new AtomicInteger();
        Job result = runner("nodeA").run("j5", items(10), item -> {
            if (done.incrementAndGet() == 3) {
                store.requestCancel("j5"); // operator cancels mid-run
            }
        });
        assertEquals(JobStatus.CANCELLED, result.status());
        assertTrue(result.completed() < 10);
    }

    @Test
    void aSecondNodeDoesNotRunaJobHeldByAnother() {
        store.create(Job.pending("j6", "reencode", "t", 3));
        store.claim("j6", "nodeA", 30_000, clock.get()); // nodeA holds a live lease

        List<String> processed = new ArrayList<>();
        Job result = runner("nodeB").run("j6", items(3), processed::add); // nodeB tries
        assertTrue(processed.isEmpty(), "nodeB must not process a job nodeA holds");
        assertFalse(result.status().terminal());
    }

    @Test
    void auditsTheLifecycle() {
        store.create(Job.pending("j7", "reencode", "t", 2));
        runner("nodeA").run("j7", items(2), item -> { });
        List<String> actions = audit.events().stream().map(AuditEvent::action).toList();
        assertTrue(actions.contains("campaign-start"));
        assertTrue(actions.contains("campaign-item"));
        assertTrue(actions.contains("campaign-complete"));
    }
}
