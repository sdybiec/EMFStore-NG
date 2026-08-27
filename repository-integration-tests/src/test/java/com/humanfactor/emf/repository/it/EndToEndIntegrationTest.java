package com.humanfactor.emf.repository.it;

import com.humanfactor.emf.repository.admin.AdminService;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.health.MaintenanceMode;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.cli.Cli;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.gateway.GatewayRequest;
import com.humanfactor.emf.repository.gateway.GatewayResponse;
import com.humanfactor.emf.repository.gateway.RepositoryGateway;
import com.humanfactor.emf.repository.migration.AttributeRenameMigration;
import com.humanfactor.emf.repository.migration.MigrationService;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.api.ValidationException;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end hardening: multiple frontends (CLI, gateway, admin, migration) over one
 * shared backend, exercising collaboration, conflict resolution, permissions, eventing,
 * administration, migration, and the trust boundary together.
 */
class EndToEndIntegrationTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.EPOCH, "seed");

    private VersioningEngineHolder holder;
    private RepositoryService rs;
    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private SecuredRepositoryService secured;
    private RepositoryGateway gateway;
    private InMemoryNotificationTransport transport;
    private MaintenanceMode maintenance;
    private AdminService admin;
    private MigrationService migration;
    private SessionId aliceSid;

    /** Small holder so the test can reach the engine for resolve/head assertions. */
    private record VersioningEngineHolder(com.humanfactor.emf.repository.server.VersioningEngine engine) {
    }

    @BeforeEach
    void setUp() {
        var provider = new InMemoryPersistenceProvider();
        var engine = new com.humanfactor.emf.repository.server.VersioningEngine(provider);
        holder = new VersioningEngineHolder(engine);
        transport = new InMemoryNotificationTransport();
        rs = new RepositoryService(engine).withNotifications(transport);

        var auth = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw").addUser("carol", "pw").addUser("op", "pw");
        sessions = new SessionManager(auth);
        acl = new AclAuthorizationStrategy();
        secured = new SecuredRepositoryService(rs, sessions, acl);
        gateway = new RepositoryGateway(secured, sessions);
        maintenance = new MaintenanceMode();
        admin = new AdminService(sessions, acl, engine, new InMemoryAuditLog(), maintenance, Set.of("op"));
        migration = new MigrationService(engine, maintenance);

        // alice shares a project (with a book) and becomes its ADMIN; grant bob WRITER
        aliceSid = sessions.login(new Credentials("alice", "pw")).id();
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        secured.share(aliceSid, P, initial, log);
        secured.grantAccess(aliceSid, P, "bob", Role.WRITER);
    }

    private String title(SessionId sid) {
        return (String) secured.checkout(sid, P).project().element(book).getAttribute("title");
    }

    @Test
    void twoClientsCollaborateAndResolveAConflict() {
        Cli alice = new Cli(secured, sessions);
        Cli bob = new Cli(secured, sessions);
        alice.execute("login alice pw");
        bob.execute("login bob pw");
        alice.execute("checkout proj");
        bob.execute("checkout proj");

        alice.execute("set book title from-alice");
        assertTrue(alice.execute("commit alice").startsWith("committed"));

        bob.execute("set book title from-bob"); // concurrent, same attribute
        assertTrue(bob.execute("commit bob").startsWith("commit rejected"));
        assertTrue(bob.execute("update --prefer-local").startsWith("merged to"));
        assertTrue(bob.execute("commit bob-merged").startsWith("committed"));

        assertEquals("from-bob", title(aliceSid)); // bob's resolution is now the head
    }

    @Test
    void unauthorizedUserIsDeniedAcrossFrontends() {
        Cli carol = new Cli(secured, sessions);
        carol.execute("login carol pw");
        assertTrue(carol.execute("checkout proj").startsWith("error:")); // no ACL grant

        String carolSid = sessions.login(new Credentials("carol", "pw")).id().value();
        GatewayResponse r = gateway.handle(GatewayRequest.get("/projects/proj/history", carolSid, Map.of()));
        assertEquals(403, r.status());
    }

    @Test
    @SuppressWarnings("unchecked")
    void gatewayReadsWhatTheCliWrote() {
        Cli alice = new Cli(secured, sessions);
        alice.execute("login alice pw");
        alice.execute("checkout proj");
        alice.execute("set book title via-cli");
        alice.execute("commit through cli");

        String sid = gateway.handle(GatewayRequest.post("/login", null,
                Map.of("username", "alice", "password", "pw"))).body().get("sessionId").toString();
        GatewayResponse hist = gateway.handle(GatewayRequest.get("/projects/proj/history", sid, Map.of()));
        List<Map<String, Object>> versions = (List<Map<String, Object>>) hist.body().get("versions");
        assertEquals(2, versions.size()); // v0 + the CLI commit
        assertEquals("through cli", versions.get(1).get("message"));
    }

    @Test
    void adminMetricsMaintenanceMigrationAndTrustBoundary() {
        // seed a title to migrate
        VersionId head = secured.headOf(aliceSid, P, Branch.DEFAULT);
        secured.commit(aliceSid, P, Branch.DEFAULT, head,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);

        // operator metrics
        SessionId opSid = sessions.login(new Credentials("op", "pw")).id();
        assertEquals(1, admin.metrics(opSid).projectCount());

        // maintenance + migration (rename title -> name), re-baselines the head
        admin.enterMaintenance(aliceSid, P);
        migration.migrate(P, Branch.DEFAULT, new AttributeRenameMigration("title", "name"), log);
        VersionId newHead = secured.headOf(aliceSid, P, Branch.DEFAULT);
        assertEquals("EMF", holder.engine().resolve(P, newHead).element(book).getAttribute("name"));

        // trust boundary: an operation on a non-existent element is rejected
        VersionId h2 = secured.headOf(aliceSid, P, Branch.DEFAULT);
        ChangePackage bad = new ChangePackage(List.of(
                new AttributeOperation(ModelElementId.fromString("ghost"), "x", null, "y")), log);
        assertThrows(ValidationException.class, () -> rs.commit(P, Branch.DEFAULT, h2, bad, log));
    }

    @Test
    void commitPublishesNotificationsToSubscribers() {
        List<VersionEvent> events = java.util.Collections.synchronizedList(new ArrayList<>());
        transport.subscribe(P, events::add);

        Cli alice = new Cli(secured, sessions);
        alice.execute("login alice pw");
        alice.execute("checkout proj");
        alice.execute("set book title watch-me");
        alice.execute("commit note");

        // Version-event fan-out is off the committing thread, so a slow subscriber cannot add commit latency;
        // waiting on the dispatch is what replaces asserting in the same breath as the commit.
        try {
            assertTrue(transport.awaitDelivered(java.time.Duration.ofSeconds(10)), "the event must be dispatched");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted waiting for version-event dispatch", e);
        }
        assertEquals(1, events.size());
        assertEquals(P, events.get(0).projectId());
    }
}
