package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.retention.RetentionPolicy;
import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.admin.health.ServerMetrics;
import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.AuditLog;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.Action;
import com.humanfactor.emf.repository.security.AuthorizationStrategy;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Administration surface (spec §13.1): every call is authenticated, authorized, and
 * audited. Project-scoped operations require {@code ADMIN} on the project; cross-project
 * and lifecycle operations require the higher <b>server-operator</b> role. The CLI and
 * console UI are frontends over this service.
 */
public final class AdminService {

    private final SessionManager sessions;
    private final AuthorizationStrategy authorization;
    private final VersioningEngine engine;
    private final AuditLog audit;
    private final MaintenanceMode maintenance;
    private final Set<String> operators;
    private final LongSupplier clock;

    public AdminService(SessionManager sessions, AuthorizationStrategy authorization,
                        VersioningEngine engine, AuditLog audit, MaintenanceMode maintenance,
                        Set<String> operators) {
        this(sessions, authorization, engine, audit, maintenance, operators, System::currentTimeMillis);
    }

    public AdminService(SessionManager sessions, AuthorizationStrategy authorization,
                        VersioningEngine engine, AuditLog audit, MaintenanceMode maintenance,
                        Set<String> operators, LongSupplier clock) {
        this.sessions = sessions;
        this.authorization = authorization;
        this.engine = engine;
        this.audit = audit;
        this.maintenance = maintenance;
        this.operators = ConcurrentHashMap.newKeySet();
        this.operators.addAll(operators);
        this.clock = clock;
    }

    // ---- server-operator (cross-project / lifecycle) --------------------------

    /** Server health/metrics snapshot (operator only). */
    public ServerMetrics metrics(SessionId sid) {
        Session s = requireOperator(sid);
        Map<String, Integer> byProject = new LinkedHashMap<>();
        int total = 0;
        for (String projectId : engine.projects()) {
            int count = engine.versionCount(projectId);
            byProject.put(projectId, count);
            total += count;
        }
        record(s, "metrics", "<server>", "projects=" + byProject.size());
        return new ServerMetrics(byProject.size(), total, byProject);
    }

    // ---- project administration ------------------------------------------------

    /** Quiesces a project for maintenance (project ADMIN or operator). */
    public void enterMaintenance(SessionId sid, String projectId) {
        Session s = requireProjectAdminOrOperator(sid, projectId);
        maintenance.enter(projectId);
        record(s, "enter-maintenance", projectId, "");
    }

    public void exitMaintenance(SessionId sid, String projectId) {
        Session s = requireProjectAdminOrOperator(sid, projectId);
        maintenance.exit(projectId);
        record(s, "exit-maintenance", projectId, "");
    }

    /** Dry-run: versions a retention policy would prune (project ADMIN). */
    public List<VersionId> retentionCandidates(SessionId sid, String projectId, String branch,
                                               RetentionPolicy policy) {
        Session s = requireProjectAdmin(sid, projectId);
        List<VersionId> candidates = policy.selectForPruning(engine.history(projectId, branch));
        record(s, "retention-candidates", projectId, "candidates=" + candidates.size());
        return candidates;
    }

    // ---- gating helpers --------------------------------------------------------

    private Session requireOperator(SessionId sid) {
        Session s = sessions.resolve(sid);
        if (!operators.contains(s.username())) {
            throw new AccessDeniedException("server-operator role required: " + s.username());
        }
        return s;
    }

    private Session requireProjectAdmin(SessionId sid, String projectId) {
        Session s = sessions.resolve(sid);
        authorization.authorize(s, projectId, Action.ADMINISTER);
        return s;
    }

    private Session requireProjectAdminOrOperator(SessionId sid, String projectId) {
        Session s = sessions.resolve(sid);
        if (operators.contains(s.username())) {
            return s;
        }
        authorization.authorize(s, projectId, Action.ADMINISTER);
        return s;
    }

    private void record(Session s, String action, String target, String detail) {
        audit.record(new AuditEvent(s.username(), clock.getAsLong(), action, target, detail, currentTraceId()));
    }

    /** The W3C trace id of the current request (propagated by the client), or {@code null} outside a request. */
    private static String currentTraceId() {
        com.humanfactor.emf.repository.tracing.SpanContext span =
                com.humanfactor.emf.repository.tracing.TraceContext.current();
        return span == null ? null : span.traceId();
    }
}
