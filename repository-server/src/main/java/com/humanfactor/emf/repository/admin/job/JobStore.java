package com.humanfactor.emf.repository.admin.job;

import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;

import java.util.List;

/**
 * Durable, fleet-shared store of campaign {@link Job}s (production-readiness PROD-11). Backing it with a
 * shared datastore ({@code JdbcJobStore}) is what lets a job <b>survive a node restart</b> (its checkpoint is
 * persisted) and <b>coordinate across the fleet</b> ({@link #claim} is an atomic lease, so only one node runs
 * a given job at a time). {@code InMemoryJobStore} is the single-JVM reference.
 */
public interface JobStore {

    /** Persists a new job. */
    void create(Job job);

    /** The job for an id, or {@code null} if unknown. */
    Job find(String id);

    /** All jobs (for operator status listings), newest first is not required. */
    List<Job> list();

    /**
     * Atomically claims a job for {@code owner} if it is claimable — {@link JobStatus#PENDING} or
     * {@link JobStatus#RUNNING} with no live lease — setting status {@code RUNNING}, the owner, and a lease
     * expiring at {@code now + leaseMillis}. Returns {@code true} iff this call won the claim. This is the
     * fleet mutex: two nodes calling {@code claim} for the same job, only one succeeds.
     */
    boolean claim(String id, String owner, long leaseMillis, long now);

    /**
     * Advances the checkpoint to {@code completed} and extends {@code owner}'s lease (a heartbeat), keeping
     * the job {@link JobStatus#RUNNING}. No-op if {@code owner} no longer holds the lease (it was stolen after
     * expiry) — the losing node must stop.
     */
    void checkpoint(String id, String owner, int completed, long leaseMillis, long now);

    /** Requests cancellation; a running job observes it at its next item boundary and stops. */
    void requestCancel(String id);

    /** Moves the job to a terminal status with a detail note and releases the lease. */
    void finish(String id, JobStatus terminal, String detail);
}
