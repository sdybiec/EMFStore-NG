package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AccessDeniedException;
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
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the Model Repositories <em>Delete-on-server</em> gate over the wire: the enablement the RCP property
 * tester ({@code RemoteProjectRoleTester}) applies is driven by {@link HttpRepositoryGateway#roleOf}, which reads
 * the ADMINISTER-gated project ACL. Against a real {@link RepositoryHttpServer}, the owner (alice) resolves to
 * {@code ADMIN} — Delete enabled — while a participant who only has READ (bob) cannot read the ACL, so her role
 * comes back {@code null} and the same predicate leaves Delete disabled. The gate matches server enforcement: bob's
 * raw delete is refused too.
 */
class DeleteGateRoleOverHttpTest {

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
    void deleteGateEnablesForTheOwnerButDisablesForANonAdmin() {
        // alice shares the project (becomes its ADMIN) and grants bob READ — bob is a legitimate participant.
        RepositoryHttpClient aliceClient = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        SessionId aliceSession = new SessionId(aliceClient.login("alice", "pw"));
        aliceClient.share(PROJECT, new InMemoryProject(), LOG);
        aliceClient.grantRole(PROJECT, "bob", Role.READER);

        RepositoryHttpClient bobClient = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        SessionId bobSession = new SessionId(bobClient.login("bob", "pw"));

        HttpRepositoryGateway aliceGateway = new HttpRepositoryGateway(aliceClient);
        HttpRepositoryGateway bobGateway = new HttpRepositoryGateway(bobClient);

        // Both see the project in their repositories view (bob has READ), so the row — and its menu — is present for both.
        assertTrue(hasProject(aliceGateway, aliceSession), "owner sees the project");
        assertTrue(hasProject(bobGateway, bobSession), "the READ participant sees the project too");

        // Over the wire: the owner resolves to ADMIN; the participant cannot read the ADMINISTER-gated ACL → null role.
        Role ownerRole = aliceGateway.roleOf(aliceSession, PROJECT, "alice");
        Role participantRole = bobGateway.roleOf(bobSession, PROJECT, "bob");
        assertEquals(Role.ADMIN, ownerRole, "owner is ADMIN");
        assertNull(participantRole, "a non-admin cannot read the ACL, so the role is unknown");

        // The Delete gate is exactly RemoteProjectRoleTester's predicate applied to the resolved role.
        assertTrue(deleteEnabled(ownerRole), "Delete-on-server is enabled for the owner");
        assertFalse(deleteEnabled(participantRole), "Delete-on-server is disabled for the non-admin");

        // And the gate reflects server enforcement: bob's raw delete (even with the correct confirmation) is refused.
        assertThrows(AccessDeniedException.class, () -> bobGateway.deleteProject(bobSession, PROJECT, PROJECT));
    }

    /** The Model Repositories Delete-on-server enablement, mirrored from {@code RemoteProjectRoleTester}. */
    private static boolean deleteEnabled(Role role) {
        return role != null && role.satisfies(Role.ADMIN);
    }

    private static boolean hasProject(HttpRepositoryGateway gateway, SessionId session) {
        return gateway.listProjects(session).stream().anyMatch(project -> project.projectId().equals(PROJECT));
    }
}
