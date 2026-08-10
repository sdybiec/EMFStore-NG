package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.clientkit.emf.EmfMappingContract;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The client-kit EMF layer's {@link EmfMappingContract}, satisfied by the real over-the-wire round-trip: the mapped
 * {@link Project} is shared to a live {@code RepositoryHttpServer} and checked out again, standing in for how a
 * non-RCP client actually moves an EMF model from author to consumer. It must preserve exactly the facets the
 * in-process reference run does — ids, scalar and enum attributes, and multi-valued containment — so the server path
 * and the mapper can never drift on what versioning an EMF model keeps (ADR 0005, Option C).
 */
class EmfMappingOverHttpConformanceTest extends EmfMappingContract {

    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final AtomicInteger SEQ = new AtomicInteger();

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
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

    @Override
    protected Project roundTrip(Project mapped) {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        String name = "Mapping-" + SEQ.incrementAndGet();
        client.share(name, mapped, LOG);
        CheckoutResult checkout = client.checkout(name, Branch.DEFAULT);
        return checkout.project();
    }
}
