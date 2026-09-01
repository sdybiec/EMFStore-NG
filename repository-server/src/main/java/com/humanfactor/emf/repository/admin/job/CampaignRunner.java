package com.humanfactor.emf.repository.admin.job;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;

import java.util.List;
import java.util.function.LongSupplier;

/**
 * Runs an admin campaign {@link Job} over a work-list, checkpointing after every item (production-readiness
 * PROD-11). A campaign is the orchestration behind long fleet actions — key-rotation→reencode,
 * migration/rebaseline, bulk re-ACL, tenant-delete. The runner provides the guarantees those need:
 *
 * <ul>
 *   <li><b>Fleet-coordinated</b> — it {@linkplain JobStore#claim claims} the job's lease first, so only one
 *       node runs a given campaign; a second node's {@code run} returns immediately.</li>
 *   <li><b>Resumable across restarts</b> — it starts from the persisted {@code completed} checkpoint, so a
 *       node that dies mid-campaign is picked up (by itself on restart, or another node once the lease
 *       expires) exactly where it left off.</li>
 *   <li><b>Retryable</b> — a failing item is retried up to a bound before the job goes {@code FAILED}
 *       (resumable later); the step must be <b>idempotent</b>, since the item at the checkpoint boundary may
 *       re-run after a crash.</li>
 *   <li><b>Cancellable</b> — an operator's {@link JobStore#requestCancel} is observed at the next item
 *       boundary.</li>
 *   <li><b>Audited</b> — start, terminal outcome, and each item recorded in the {@link AuditLog}.</li>
 * </ul>
 */
public final class CampaignRunner {

    /** One unit of campaign work; must be idempotent (it may re-run at a checkpoint boundary after a crash). */
    @FunctionalInterface
    public interface Step {
        void apply(String item) throws Exception;
    }

    private final JobStore store;
    private final AuditLog audit;
    private final String nodeId;
    private final LongSupplier clock;
    private int maxAttempts = 3;      // 1 try + 2 retries
    private long leaseMillis = 30_000;

    public CampaignRunner(JobStore store, AuditLog audit, String nodeId) {
        this(store, audit, nodeId, System::currentTimeMillis);
    }

    /** Test seam: inject a deterministic millisecond clock. */
    CampaignRunner(JobStore store, AuditLog audit, String nodeId, LongSupplier clock) {
        this.store = store;
        this.audit = audit;
        this.nodeId = nodeId;
        this.clock = clock;
    }

    /** Sets how many times an item is attempted before the job fails (default 3). */
    public CampaignRunner withMaxAttempts(int maxAttempts) {
        this.maxAttempts = Math.max(1, maxAttempts);
        return this;
    }

    /** Sets the fleet lease duration a claim/heartbeat grants (default 30s). */
    public CampaignRunner withLeaseMillis(long leaseMillis) {
        this.leaseMillis = leaseMillis;
        return this;
    }

    /**
     * Runs (or resumes) job {@code id} over {@code items}, applying {@code step} to each. Returns the final
     * {@link Job} snapshot. If another node holds the job's lease (or it is already terminal), returns the
     * current snapshot without doing work.
     */
    public Job run(String id, List<String> items, Step step) {
        if (!store.claim(id, nodeId, leaseMillis, clock.getAsLong())) {
            return store.find(id); // another node owns it, or it is terminal
        }
        Job job = store.find(id);
        int start = job.completed();
        // The lease goes in the start record because it is the answer to "how long before another node takes
        // this over", which an operator watching a stuck campaign needs and could otherwise only infer from
        // config they may not be looking at. It is also the only moment the value is visible: `finish` zeroes
        // lease_expiry, so after the run the row no longer says what the lease was.
        audit(id, "campaign-start", job.type(),
                "from=" + start + " total=" + items.size() + " lease=" + leaseMillis + "ms");

        for (int i = start; i < items.size(); i++) {
            if (store.find(id).cancelRequested()) {
                store.finish(id, JobStatus.CANCELLED, "cancelled at item " + i);
                audit(id, "campaign-cancelled", job.type(), "at=" + i);
                return store.find(id);
            }
            String item = items.get(i);
            try {
                attemptWithRetry(step, item);
            } catch (Exception e) {
                // The attempt count is part of the failure, not decoration: without it an operator reading
                // "item 3 failed" cannot tell a budget of 1 from a budget of 5, and neither can a test -- which
                // is what left vellum.campaign.max-attempts unprovable while the lease beside it was observable.
                String spent = " after " + maxAttempts + (maxAttempts == 1 ? " attempt" : " attempts");
                store.finish(id, JobStatus.FAILED, "item " + i + " (" + item + ")" + spent + ": " + message(e));
                audit(id, "campaign-failed", job.type(),
                        "at=" + i + " item=" + item + " attempts=" + maxAttempts + " error=" + message(e));
                return store.find(id);
            }
            store.checkpoint(id, nodeId, i + 1, leaseMillis, clock.getAsLong());
            audit(id, "campaign-item", job.type(), "done=" + (i + 1) + "/" + items.size() + " item=" + item);

            Job after = store.find(id);
            if (!nodeId.equals(after.owner())) {
                // Lease stolen after expiry — another node has taken over; stop to avoid double-processing.
                audit(id, "campaign-lease-lost", job.type(), "at=" + (i + 1));
                return after;
            }
        }

        store.finish(id, JobStatus.COMPLETED, "completed " + items.size() + " items");
        audit(id, "campaign-complete", job.type(), "items=" + items.size());
        return store.find(id);
    }

    private void attemptWithRetry(Step step, String item) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                step.apply(item);
                return;
            } catch (Exception e) {
                last = e; // retry immediately; a backing-off scheduler is a deployer concern
            }
        }
        throw last;
    }

    private void audit(String id, String action, String type, String detail) {
        audit.record(new AuditEvent(nodeId, 0L, action, "job:" + id, type + " " + detail));
    }

    private static String message(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }
}
