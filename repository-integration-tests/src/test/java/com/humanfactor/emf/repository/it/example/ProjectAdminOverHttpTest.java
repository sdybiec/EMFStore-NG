package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The M4 project-catalog extensions end-to-end over HTTP: {@code listProjects} filters by READ, and
 * {@code deleteProject} requires ADMINISTER plus a typed confirmation.
 */
class ProjectAdminOverHttpTest {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw").addUser("bob", "pw");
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

    private RepositoryHttpClient clientFor(String user) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login(user, "pw");
        return client;
    }

    @Test
    void listProjectsFiltersByReadAccess() {
        RepositoryHttpClient alice = clientFor("alice");
        alice.share("P1", new InMemoryProject(), LOG); // alice becomes ADMIN of P1
        alice.share("P2", new InMemoryProject(), LOG);

        assertEquals(List.of("P1", "P2"), alice.listProjects());

        RepositoryHttpClient bob = clientFor("bob");
        assertTrue(bob.listProjects().isEmpty(), "bob may not READ alice's projects");
    }

    @Test
    void deleteProjectRequiresAdministerAndTypedConfirmation() {
        RepositoryHttpClient alice = clientFor("alice");
        alice.share("P1", new InMemoryProject(), LOG);
        RepositoryHttpClient bob = clientFor("bob");

        // Not the owner → denied.
        assertThrows(AccessDeniedException.class, () -> bob.deleteProject("P1", "P1"));
        // Owner, but the confirmation does not match the project id → rejected.
        assertThrows(IllegalArgumentException.class, () -> alice.deleteProject("P1", "wrong"));

        // Owner with the correct confirmation → gone.
        alice.deleteProject("P1", "P1");
        assertTrue(alice.listProjects().isEmpty());
    }
}
