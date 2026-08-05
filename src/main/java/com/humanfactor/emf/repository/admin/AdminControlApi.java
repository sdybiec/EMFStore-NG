package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The operator control surface (production-readiness PROD-18): the read + privileged-command API that ties
 * together the fleet controls built across the backlog — node drain (PROD-04), campaign jobs (PROD-11), and
 * tenant lifecycle / legal hold (PROD-10, PROD-16) — behind a single <b>operator auth tier</b> and a complete
 * admin-action audit trail. Every call resolves the session, checks it holds the server-operator role
 * (distinct from project ACLs), and records the action.
 *
 * <p>The dependencies are optional (a deployment may not wire all of them); a command against an unwired
 * subsystem is refused. This is the API the {@link AdminCli} and any thin control UI drive.
 */
public final class AdminControlApi {

    private final SessionManager sessions;
    private final Set<String> operators;
    private final AuditLog audit;
    private final LongSupplier clock;

    private NodeHealth health;          // node drain / readiness
    private JobStore jobs;              // campaign jobs
    private TenantLifecycle tenants;    // tenant lifecycle + legal hold
    private com.humanfactor.emf.repository.server.ConfigurableSnapshotPolicy snapshots; // per-project snapshot interval
    private AdminEventBus events;       // null ⇒ no real-time push

    /** The snapshot interval for a project: the effective value, the override (or null), and the default. */
    public record SnapshotInterval(String project, int effective, Integer override, int defaultInterval) {
    }

    public AdminControlApi(SessionManager sessions, Set<String> operators, AuditLog audit) {
        this(sessions, operators, audit, System::currentTimeMillis);
    }

    public AdminControlApi(SessionManager sessions, Set<String> operators, AuditLog audit, LongSupplier clock) {
        this.sessions = sessions;
        this.operators = ConcurrentHashMap.newKeySet();
        this.operators.addAll(operators);
        this.audit = audit;
        this.clock = clock;
    }

    public AdminControlApi withHealth(NodeHealth health) {
        this.health = health;
        return this;
    }

    public AdminControlApi withJobs(JobStore jobs) {
        this.jobs = jobs;
        return this;
    }

    public AdminControlApi withTenants(TenantLifecycle tenants) {
        this.tenants = tenants;
        return this;
    }

    /**
     * Attaches an {@link AdminEventBus} (real-time push): each command publishes an {@link AdminEvent} hint so
     * subscribed consoles refresh live. Wire the same bus into {@code AdminHttpServer.withEvents} for the SSE
     * stream. Optional — absent it, the API behaves identically, just without push.
     */
    public AdminControlApi withEventBus(AdminEventBus events) {
        this.events = events;
        return this;
    }

    /**
     * Manages per-project snapshot-interval overrides (the space/time knob behind {@code resolve}). Supply the
     * same {@link com.humanfactor.emf.repository.server.ConfigurableSnapshotPolicy} the versioning engine
     * consults, so a change here takes effect on future commits.
     */
    public AdminControlApi withSnapshotPolicy(
            com.humanfactor.emf.repository.server.ConfigurableSnapshotPolicy snapshots) {
        this.snapshots = snapshots;
        return this;
    }

    /** Authorizes {@code sid} as a server operator or throws — for gating the SSE stream, which runs no command. */
    public void authorizeOperator(SessionId sid) {
        requireOperator(sid);
    }

    /** A project's snapshot interval — effective value, override (or null), and the default. */
    public SnapshotInterval snapshotInterval(SessionId sid, String projectId) {
        requireOperator(sid);
        var policy = require(snapshots, "snapshots");
        return new SnapshotInterval(projectId, policy.intervalFor(projectId),
                policy.overrideFor(projectId), policy.defaultInterval());
    }

    /** Overrides a project's snapshot interval (affects future commits only; {@code interval >= 1}). */
    public void setSnapshotInterval(SessionId sid, String projectId, int interval) {
        Session s = requireOperator(sid);
        require(snapshots, "snapshots").setInterval(projectId, interval);
        record(s, "snapshot-interval-set", projectId, "interval=" + interval);
        emit("snapshot", "set", projectId);
    }

    /** Clears a project's override, reverting it to the default. */
    public void clearSnapshotInterval(SessionId sid, String projectId) {
        Session s = requireOperator(sid);
        require(snapshots, "snapshots").clear(projectId);
        record(s, "snapshot-interval-clear", projectId, "");
        emit("snapshot", "clear", projectId);
    }

    // ---- reads -----------------------------------------------------------------

    /** The node's readiness snapshot (operator only). */
    public NodeHealth.Readiness nodeReadiness(SessionId sid) {
        requireOperator(sid);
        return require(health, "health").readiness();
    }

    /** All campaign jobs (operator only). */
    public List<Job> listJobs(SessionId sid) {
        requireOperator(sid);
        return require(jobs, "jobs").list();
    }

    /** A tenant's lifecycle status (operator only). */
    public TenantStatus tenantStatus(SessionId sid, String tenant) {
        requireOperator(sid);
        return require(tenants, "tenants").status(tenant);
    }

    // ---- privileged commands (each audited) ------------------------------------

    /** Begins draining this node for a rolling deploy. */
    public void drainNode(SessionId sid) {
        Session s = requireOperator(sid);
        require(health, "health").beginDrain();
        record(s, "node-drain", "<node>", "");
        emit("node", "drain", "<node>");
    }

    /** Requests cancellation of a running campaign. */
    public void cancelJob(SessionId sid, String jobId) {
        Session s = requireOperator(sid);
        require(jobs, "jobs").requestCancel(jobId);
        record(s, "job-cancel", "job:" + jobId, "");
        emit("job", "cancel", jobId);
    }

    /** Suspends a tenant (block writes, keep data). */
    public void suspendTenant(SessionId sid, String tenant) {
        Session s = requireOperator(sid);
        require(tenants, "tenants").suspend(tenant);
        record(s, "tenant-suspend", tenant, "");
        emit("tenant", "suspend", tenant);
    }

    /** Resumes a suspended tenant. */
    public void resumeTenant(SessionId sid, String tenant) {
        Session s = requireOperator(sid);
        require(tenants, "tenants").resume(tenant);
        record(s, "tenant-resume", tenant, "");
        emit("tenant", "resume", tenant);
    }

    /** Crypto-shred deletes a tenant (confirmation must equal the tenant id; refused under legal hold). */
    public void deleteTenant(SessionId sid, String tenant, String confirmation) {
        Session s = requireOperator(sid);
        require(tenants, "tenants").delete(tenant, confirmation);
        record(s, "tenant-delete", tenant, "crypto-shred");
        emit("tenant", "delete", tenant);
    }

    public void placeLegalHold(SessionId sid, String tenant) {
        Session s = requireOperator(sid);
        require(tenants, "tenants").placeLegalHold(tenant);
        record(s, "legal-hold-place", tenant, "");
        emit("tenant", "hold", tenant);
    }

    public void releaseLegalHold(SessionId sid, String tenant) {
        Session s = requireOperator(sid);
        require(tenants, "tenants").releaseLegalHold(tenant);
        record(s, "legal-hold-release", tenant, "");
        emit("tenant", "release", tenant);
    }

    // ---- gating ----------------------------------------------------------------

    private Session requireOperator(SessionId sid) {
        Session s = sessions.resolve(sid);
        if (!operators.contains(s.username())) {
            throw new AccessDeniedException("server-operator role required: " + s.username());
        }
        return s;
    }

    private static <T> T require(T dependency, String name) {
        if (dependency == null) {
            throw new AdminNotConfiguredException(name);
        }
        return dependency;
    }

    private void record(Session s, String action, String target, String detail) {
        audit.record(new AuditEvent(s.username(), clock.getAsLong(), action, target, detail));
    }

    private void emit(String kind, String action, String target) {
        if (events != null) {
            events.publish(new AdminEvent(kind, action, target));
        }
    }
}
