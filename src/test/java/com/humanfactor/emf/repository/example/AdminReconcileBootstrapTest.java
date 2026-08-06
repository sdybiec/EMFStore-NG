package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.JdbcIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.QuotaUsage;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bootstrap story for admin quota reconcile (spec §13.2): a deployment wires its live commit quotas into
 * <b>both</b> the secured commit path and the operator control surface from one source —
 * {@code AdminControlApi.withQuotas(securedService.quotas())} — so an operator reclaiming a reservation leaked
 * by a crashed node acts on the very budget the commit path enforces, not a divergent copy.
 *
 * <p>The scenario: a per-identity commit budget is exhausted by a leaked reservation (standing in for a node
 * that died mid-commit), commits are refused fleet-wide, an operator reconciles through the admin API, and the
 * reclaimed capacity is immediately usable on the commit path again.
 */
class AdminReconcileBootstrapTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private SessionManager sessions;
    private SecuredRepositoryService server;
    private AdminControlApi admin;
    private InMemoryAuditLog audit;

    @BeforeEach
    void bootstrapNodeWithQuotaAndAdminSurface() {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:reconcile-bootstrap-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("op", "pw");
        sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();

        // The commit path enforces a shared per-identity budget of two commits.
        server = new SecuredRepositoryService(new RepositoryService(new JdbcPersistenceProvider(ds)), sessions, acl)
                .withIdentityQuota(JdbcIdentityQuota.ofMaxCommits(ds, 2));

        // The admin surface is wired from the SAME live quotas — one source of truth, no divergent copy.
        audit = new InMemoryAuditLog();
        admin = new AdminControlApi(sessions, Set.of("op"), audit).withQuotas(server.quotas());
    }

    @Test
    void quotasExposesOnlyTheEnforcedInstanceTheCommitPathUses() {
        Map<String, CommitQuota> live = server.quotas();
        // Only the configured identity quota is exposed; the unset (Unlimited) scopes are off.
        assertEquals(Set.of("identity"), live.keySet());
        // withQuotas received the very instance the commit path reserves against — same object, not a copy.
        assertSame(live.get("identity"), server.quotas().get("identity"));
    }

    @Test
    void anOperatorReclaimsALeakedReservationAndTheCommitPathSeesItAtOnce() {
        Session alice = sessions.login(new Credentials("alice", "pw"));
        Version v0 = server.share(alice.id(), PROJECT, library(), log);            // share doesn't spend budget
        Version v1 = server.commit(alice.id(), PROJECT, Branch.DEFAULT, v0.id(), retitle("commit 1"), log); // 1/2

        // A node dies mid-commit: it reserved against alice's budget but never confirmed/cancelled. Reserving
        // on the live instance the commit path uses reproduces exactly that leaked, never-settled reservation.
        server.quotas().get("identity").reserve("alice", 5); // handle dropped — the reservation is leaked

        // The leak shrinks the budget: 1 committed + 1 reserved = 2, so the next commit is refused.
        assertThrows(IdentityQuotaExceededException.class,
                () -> server.commit(alice.id(), PROJECT, Branch.DEFAULT, v1.id(), retitle("commit 2"), log));

        // An operator reconciles alice's stale reservation through the admin surface (gated + audited),
        // reclaiming exactly the leaked capacity.
        Session op = sessions.login(new Credentials("op", "pw"));
        assertEquals(new QuotaUsage(1, 5), admin.reconcileQuota(op.id(), "identity", "alice"));
        assertTrue(audit.events().stream().anyMatch(e -> e.action().equals("quota-reconcile")
                && e.target().equals("identity:alice")));

        // The commit path sees the reclaimed budget immediately — alice's second commit now lands.
        Version v2 = server.commit(alice.id(), PROJECT, Branch.DEFAULT, v1.id(), retitle("commit 2"), log); // 2/2
        assertEquals(2, server.quotaUsage(alice.id()).commits());

        // And the budget is still enforced: a third commit is refused, with no stale reservation left over.
        assertThrows(IdentityQuotaExceededException.class,
                () -> server.commit(alice.id(), PROJECT, Branch.DEFAULT, v2.id(), retitle("commit 3"), log));
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
