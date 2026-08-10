package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.clientkit.files.BlobTransport;
import com.humanfactor.emf.repository.clientkit.files.HttpBlobTransport;
import com.humanfactor.emf.repository.clientkit.testkit.BlobTransportContract;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The production {@link HttpBlobTransport} satisfies the same {@link BlobTransportContract} as the in-memory fake,
 * verified against a real {@code RepositoryHttpServer} + {@code InMemoryBlobStore}. This is the run that pins the
 * HTTP binding to the seam's behaviour — notably the missing-blob case (404 → {@code null}, not an exception),
 * which the binding maps explicitly and which a naive implementation would get wrong.
 */
class HttpBlobTransportConformanceTest extends BlobTransportContract {

    private RepositoryHttpServer server;
    private HttpBlobTransport transport;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).withBlobStore(new InMemoryBlobStore()).start();

        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
        transport = new HttpBlobTransport(client);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Override
    protected BlobTransport transport() {
        return transport;
    }
}
