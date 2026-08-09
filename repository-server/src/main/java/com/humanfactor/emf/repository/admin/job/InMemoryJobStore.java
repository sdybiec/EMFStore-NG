package com.humanfactor.emf.repository.admin.job;

import com.humanfactor.emf.repository.api.admin.Job;
import com.humanfactor.emf.repository.api.admin.JobStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single-JVM reference {@link JobStore}. All mutations are synchronized so the {@link #claim} lease is a real
 * mutex within the process — the in-memory analogue of the atomic {@code UPDATE ... WHERE lease expired} a
 * {@code JdbcJobStore} uses to coordinate a fleet.
 */
public final class InMemoryJobStore implements JobStore {

    private final Map<String, Job> jobs = new LinkedHashMap<>();

    @Override
    public synchronized void create(Job job) {
        if (jobs.containsKey(job.id())) {
            throw new IllegalStateException("job already exists: " + job.id());
        }
        jobs.put(job.id(), job);
    }

    @Override
    public synchronized Job find(String id) {
        return jobs.get(id);
    }

    @Override
    public synchronized List<Job> list() {
        return new ArrayList<>(jobs.values());
    }

    @Override
    public synchronized boolean claim(String id, String owner, long leaseMillis, long now) {
        Job job = jobs.get(id);
        if (job == null || job.status().terminal()) {
            return false;
        }
        if (job.leaseLive(now) && !owner.equals(job.owner())) {
            return false; // held by another live owner
        }
        jobs.put(id, new Job(id, job.type(), job.target(), JobStatus.RUNNING, job.total(), job.completed(),
                job.cancelRequested(), job.detail(), owner, now + leaseMillis));
        return true;
    }

    @Override
    public synchronized void checkpoint(String id, String owner, int completed, long leaseMillis, long now) {
        Job job = jobs.get(id);
        if (job == null || !owner.equals(job.owner()) || !job.leaseLive(now)) {
            return; // lease lost — the caller must stop
        }
        jobs.put(id, new Job(id, job.type(), job.target(), JobStatus.RUNNING, job.total(), completed,
                job.cancelRequested(), job.detail(), owner, now + leaseMillis));
    }

    @Override
    public synchronized void requestCancel(String id) {
        Job job = jobs.get(id);
        if (job != null && !job.status().terminal()) {
            jobs.put(id, new Job(id, job.type(), job.target(), job.status(), job.total(), job.completed(),
                    true, job.detail(), job.owner(), job.leaseExpiry()));
        }
    }

    @Override
    public synchronized void finish(String id, JobStatus terminal, String detail) {
        Job job = jobs.get(id);
        if (job != null) {
            jobs.put(id, new Job(id, job.type(), job.target(), terminal, job.total(), job.completed(),
                    job.cancelRequested(), detail, null, 0L));
        }
    }
}
