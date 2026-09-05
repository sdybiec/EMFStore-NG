package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.repo.HttpRepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.testkit.RepositoryGatewayContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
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

/**
 * The production {@link HttpRepositoryGateway} satisfies the same {@link RepositoryGatewayContract} as the fake,
 * verified against a real {@code RepositoryHttpServer} with the two contract projects shared by alice.
 */
class HttpRepositoryGatewayConformanceTest extends RepositoryGatewayContract {

    private RepositoryHttpServer server;
    private HttpRepositoryGateway gateway;
    private SessionId session;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();

        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        String sid = client.login("alice", "pw");
        LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_000), "share");
        client.share(PROJECT_A, seed(), log, null, CONTENT_TYPE_A); // ADR 0014 — pinned by the contract
        client.share(PROJECT_B, seed(), log);
        gateway = new HttpRepositoryGateway(client);
        session = new SessionId(sid);
    }

    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("x"), "Thing"));
        return project;
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Override
    protected RepositoryGateway gateway() {
        return gateway;
    }

    @Override
    protected SessionId session() {
        return session;
    }

    @Override
    protected String principal() {
        return "alice"; // the user that shared both contract projects, so ADMIN on both
    }
}
