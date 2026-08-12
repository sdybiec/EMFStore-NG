package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the Model Repositories <em>Project Properties</em> gate over the wire — the mirror of the Delete gate. The
 * enablement the RCP property tester ({@code RemoteProjectRoleTester}) applies for Properties requires only READ,
 * and reads {@code RemoteRoles.of} which defaults an unresolved role to {@code READER} (every listed project is
 * readable). So against a real {@link RepositoryHttpServer}, Properties stays <em>enabled</em> for a participant
 * who only has READ (bob) even though her role cannot be read from the ADMINISTER-gated ACL — and, crucially, the
 * action itself works: {@link HttpRepositoryGateway#details} returns for bob, degrading the unreadable ACL to an
 * empty grant map (the dialog shows the role as unknown) while still surfacing head and branches.
 */
class ProjectPropertiesGateRoleOverHttpTest {

    private static final String PROJECT = "regatta";
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void propertiesGateEnablesForOwnerAndNonAdminAlikeAndTheActionWorks() {
        // alice shares the project (becomes ADMIN) and grants bob READ — bob is a legitimate participant.
        RepositoryHttpClient aliceClient = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        SessionId aliceSession = new SessionId(aliceClient.login("alice", "pw"));
        aliceClient.share(PROJECT, new InMemoryProject(), LOG);
        aliceClient.grantRole(PROJECT, "bob", Role.READER);

        RepositoryHttpClient bobClient = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        SessionId bobSession = new SessionId(bobClient.login("bob", "pw"));

        HttpRepositoryGateway aliceGateway = new HttpRepositoryGateway(aliceClient);
        HttpRepositoryGateway bobGateway = new HttpRepositoryGateway(bobClient);

        // Over the wire the owner resolves to ADMIN and the READ participant's role is unknown (ACL is ADMINISTER-gated).
        Role ownerRole = aliceGateway.roleOf(aliceSession, PROJECT, "alice");
        Role participantRole = bobGateway.roleOf(bobSession, PROJECT, "bob");
        assertEquals(Role.ADMIN, ownerRole, "owner is ADMIN");
        assertNull(participantRole, "a non-admin cannot read the ACL, so the role is unknown");

        // The Properties gate is RemoteProjectRoleTester's READER predicate over RemoteRoles.of — enabled for BOTH,
        // because an unresolved role defaults to READER (every listed project is readable).
        assertTrue(propertiesEnabled(ownerRole), "Properties is enabled for the owner");
        assertTrue(propertiesEnabled(participantRole), "Properties is enabled for the non-admin too");

        // And the action actually works over the wire for the non-admin: details returns head + branches; the
        // unreadable ACL degrades to an empty grant map, so the dialog shows the role as unknown rather than failing.
        RemoteProjectDetails bobView = bobGateway.details(bobSession, PROJECT);
        assertEquals(PROJECT, bobView.projectId());
        assertNotNull(bobView.head(), "the non-admin still sees the head version");
        assertTrue(bobView.branches().contains(Branch.DEFAULT), "and the branches: " + bobView.branches());
        assertTrue(bobView.grants().isEmpty(), "but the ADMINISTER-gated ACL is not readable → empty grants");
        assertNull(bobView.roleOf("bob"), "so the dialog shows the caller's role as unknown");

        // For the owner, the same call surfaces the full ACL and her ADMIN role.
        RemoteProjectDetails aliceView = aliceGateway.details(aliceSession, PROJECT);
        assertEquals(Role.ADMIN, aliceView.roleOf("alice"), "the owner sees her ADMIN role in Properties");
        assertEquals("alice", aliceView.headAuthor(), "and the head author");
    }

    /**
     * The Model Repositories Project-Properties enablement, mirrored from {@code RemoteProjectRoleTester} reading
     * {@code RemoteRoles.of} — an unresolved role defaults to {@link Role#READER}.
     */
    private static boolean propertiesEnabled(Role resolvedRole) {
        Role effective = resolvedRole == null ? Role.READER : resolvedRole;
        return effective.satisfies(Role.READER);
    }
}
