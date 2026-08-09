package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.job.Job;
import com.humanfactor.emf.repository.admin.health.NodeHealth;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.codec.IntegrityVerifier;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import com.humanfactor.emf.repository.api.backup.IntegrityReport;

/**
 * A headless operator CLI over the {@link AdminControlApi} (production-readiness PROD-18). {@link #execute(String)}
 * runs one command and returns its output, so the CLI is fully unit-testable; a {@code main} wires it to
 * stdin/stdout. Privileged commands require an operator login first; every one flows through the API's
 * operator-auth check and admin-action audit.
 */
public final class AdminCli {

    private final AdminControlApi api;
    private final SessionManager sessions;
    private SessionId session; // set by `login`

    public AdminCli(AdminControlApi api, SessionManager sessions) {
        this.api = api;
        this.sessions = sessions;
    }

    public String execute(String line) {
        String[] t = line.trim().split("\\s+");
        if (t.length == 0 || t[0].isEmpty()) {
            return "";
        }
        try {
            return switch (t[0]) {
                case "login" -> login(t);
                case "status" -> status();
                case "drain" -> { api.drainNode(require()); yield "node draining"; }
                case "jobs" -> jobs();
                case "job-cancel" -> { api.cancelJob(require(), arg(t, 1)); yield "cancel requested for " + t[1]; }
                case "tenant-status" -> "tenant " + t[1] + ": " + api.tenantStatus(require(), arg(t, 1));
                case "suspend" -> { api.suspendTenant(require(), arg(t, 1)); yield "suspended " + t[1]; }
                case "resume" -> { api.resumeTenant(require(), arg(t, 1)); yield "resumed " + t[1]; }
                case "delete" -> { api.deleteTenant(require(), arg(t, 1), arg(t, 2)); yield "deleted (crypto-shred) " + t[1]; }
                case "hold" -> { api.placeLegalHold(require(), arg(t, 1)); yield "legal hold placed on " + t[1]; }
                case "release" -> { api.releaseLegalHold(require(), arg(t, 1)); yield "legal hold released on " + t[1]; }
                case "quotas" -> String.join(" ", api.quotaNames(require()));
                case "quota-usage" -> usage(arg(t, 1), arg(t, 2));
                case "reconcile" -> reconcile(arg(t, 1), arg(t, 2));
                case "quota-budget" -> quotaBudget(arg(t, 1), arg(t, 2), arg(t, 3));
                case "acl" -> acl(arg(t, 1));
                case "acl-grant" -> aclGrant(arg(t, 1), arg(t, 2), arg(t, 3));
                case "acl-revoke" -> aclRevoke(arg(t, 1), arg(t, 2));
                case "config" -> config();
                case "config-set" -> { api.setConfig(require(), arg(t, 1), arg(t, 2)); yield "set " + t[1] + " = " + t[2]; }
                case "config-reset" -> { api.resetConfig(require(), arg(t, 1)); yield "reset " + t[1]; }
                case "audit" -> audit(t.length > 1 ? Integer.parseInt(t[1]) : 20);
                case "backup" -> backup(arg(t, 1));
                case "verify" -> verify(arg(t, 1));
                case "restore" -> restore(arg(t, 1));
                case "help" -> help();
                default -> "error: unknown command '" + t[0] + "' (try help)";
            };
        } catch (AccessDeniedException e) {
            return "denied: " + e.getMessage();
        } catch (IOException e) {
            return "error: " + e.getMessage();
        } catch (IllegalArgumentException | IllegalStateException e) {
            return "error: " + e.getMessage();
        } catch (RuntimeException e) {
            return "error: " + e.getMessage();
        }
    }

    private String usage(String quota, String subject) {
        var u = api.quotaUsage(require(), quota, subject);
        return quota + " " + subject + ": commits=" + u.commits() + " ops=" + u.operations();
    }

    private String config() {
        var entries = api.configEntries(require());
        if (entries.isEmpty()) {
            return "(no mutable config)";
        }
        StringBuilder b = new StringBuilder();
        for (var e : entries) {
            b.append(e.key()).append(" = ").append(e.value());
            if (e.overridden()) {
                b.append(" (overridden, default ").append(e.defaultValue()).append(')');
            }
            b.append('\n');
        }
        return b.toString().stripTrailing();
    }

    private String reconcile(String quota, String subject) {
        var released = api.reconcileQuota(require(), quota, subject);
        return "reconciled " + quota + " " + subject + ": released commits="
                + released.commits() + " ops=" + released.operations();
    }

    private String quotaBudget(String quota, String maxCommits, String maxOperations) {
        api.setQuotaBudget(require(), quota, Long.parseLong(maxCommits), Long.parseLong(maxOperations));
        return "budget for " + quota + " set: maxCommits=" + maxCommits + " maxOperations=" + maxOperations;
    }

    private String acl(String project) {
        var grants = api.listAcl(require(), project);
        if (grants.isEmpty()) {
            return "(no grants on " + project + ")";
        }
        StringBuilder b = new StringBuilder();
        for (var g : grants) {
            b.append(g.username()).append(' ').append(g.role().name()).append('\n');
        }
        return b.toString().stripTrailing();
    }

    private String aclGrant(String project, String user, String role) {
        api.grantRole(require(), project, user,
                com.humanfactor.emf.repository.security.Role.valueOf(role.toUpperCase(java.util.Locale.ROOT)));
        return "granted " + role.toUpperCase(java.util.Locale.ROOT) + " to " + user + " on " + project;
    }

    private String aclRevoke(String project, String user) {
        api.revokeRole(require(), project, user);
        return "revoked " + user + " on " + project;
    }

    private String audit(int limit) {
        var events = api.recentAudit(require(), limit);
        if (events.isEmpty()) {
            return "(no audit events)";
        }
        StringBuilder b = new StringBuilder();
        for (var e : events) { // newest first
            b.append(e.timestamp()).append(' ').append(e.actor()).append(' ').append(e.action())
                    .append(' ').append(e.target());
            if (e.detail() != null && !e.detail().isEmpty()) {
                b.append(" (").append(e.detail()).append(')');
            }
            b.append('\n');
        }
        return b.toString().stripTrailing();
    }

    private String backup(String file) throws IOException {
        try (OutputStream out = Files.newOutputStream(Path.of(file))) {
            api.backupStore(require(), out);
        }
        return "backup written to " + file;
    }

    private String verify(String file) throws IOException {
        IntegrityReport report;
        try (InputStream in = Files.newInputStream(Path.of(file))) {
            report = api.verifyBackup(require(), in);
        }
        if (report.ok()) {
            return "archive OK (" + file + ")";
        }
        StringBuilder b = new StringBuilder("archive has ").append(report.problems().size()).append(" problem(s):");
        report.problems().forEach(p -> b.append("\n  ").append(p.projectId()).append(": ").append(p.detail()));
        return b.toString();
    }

    private String restore(String file) throws IOException {
        try (InputStream in = Files.newInputStream(Path.of(file))) {
            api.restoreStore(require(), in, "restore");
        }
        return "restored from " + file;
    }

    private String login(String[] t) {
        Session s = sessions.login(new Credentials(arg(t, 1), arg(t, 2)));
        this.session = s.id();
        return "logged in as " + s.username();
    }

    private String status() {
        NodeHealth.Readiness r = api.nodeReadiness(require());
        return "node: state=" + r.state() + " ready=" + r.ready() + " checks=" + r.checks().size();
    }

    private String jobs() {
        StringBuilder b = new StringBuilder();
        for (Job j : api.listJobs(require())) {
            b.append(j.id()).append(' ').append(j.type()).append(' ').append(j.status())
                    .append(' ').append(j.completed()).append('/').append(j.total()).append('\n');
        }
        return b.length() == 0 ? "(no jobs)" : b.toString().stripTrailing();
    }

    private static String help() {
        return "commands: login <u> <pw> | status | drain | jobs | job-cancel <id> |\n"
                + "  tenant-status <t> | suspend <t> | resume <t> | delete <t> <confirm=t> |\n"
                + "  hold <t> | release <t> | quotas | quota-usage <quota> <subject> |\n"
                + "  reconcile <quota> <subject> | quota-budget <quota> <maxCommits> <maxOperations> |\n"
                + "  acl <project> | acl-grant <project> <user> <role> |\n"
                + "  acl-revoke <project> <user> | config | config-set <key> <value> | config-reset <key> |\n"
                + "  audit [n] | backup <file> | verify <file> | restore <file> | help";
    }

    private SessionId require() {
        if (session == null) {
            throw new AccessDeniedException("not logged in (try: login <user> <pw>)");
        }
        return session;
    }

    private static String arg(String[] t, int i) {
        if (i >= t.length) {
            throw new IllegalArgumentException("missing argument " + i);
        }
        return t[i];
    }
}
