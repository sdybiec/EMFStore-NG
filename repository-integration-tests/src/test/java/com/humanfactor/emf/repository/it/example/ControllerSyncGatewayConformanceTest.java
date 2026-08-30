package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.clientkit.sync.SyncGateway;
import com.humanfactor.emf.repository.clientkit.testkit.SyncGatewayContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

/**
 * The production {@link ControllerSyncGateway} satisfies the same {@link SyncGatewayContract} as the in-memory fake,
 * against a real {@code RepositoryHttpServer} — closing the last seam in the ADR 0004 conformance TCK. Every other
 * gateway in the kit already had this pair; this one carries the most protocol and had neither half.
 *
 * <p>Each scenario is built the way it actually arises: a second client, checked out from the same share, commits
 * ahead of the one under test. {@code CONFLICTING} has both clients editing the <em>same</em> attribute of the same
 * element, {@code DIRTY_AND_STALE} has them editing different ones, and the difference between those two fixtures
 * is the whole distinction the seam has to get right.
 */
class ControllerSyncGatewayConformanceTest extends SyncGatewayContract {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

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

        InMemoryProject initial = new InMemoryProject();
        ModelElement element = ModelElement.create(X, "Thing");
        element.setAttribute("title", "orig");
        initial.addElement(element);
        login().share("P", initial, LOG);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Override
    protected SyncGateway gateway(Scenario scenario) {
        RepositoryHttpClient mine = login();
        CheckoutResult checkout = mine.checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());

        switch (scenario) {
            case CLEAN -> { }
            case DIRTY -> space.record(title("local"));
            case STALE -> otherClientCommits(title("remote"));
            case DIRTY_AND_STALE -> {
                space.record(subtitle("local"));       // a different attribute: no contention
                otherClientCommits(title("remote"));
            }
            case CONFLICTING -> {
                space.record(title("local"));          // the same attribute: a hard conflict
                otherClientCommits(title("remote"));
            }
        }
        return new ControllerSyncGateway(mine, space);
    }

    /** A second client, checked out from the same share, commits ahead of the gateway under test. */
    private void otherClientCommits(AttributeOperation edit) {
        RepositoryHttpClient other = login();
        CheckoutResult checkout = other.checkout("P", Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace("P", checkout.project(), checkout.version());
        space.record(edit);
        new ControllerSyncGateway(other, space).commit(LOG);
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        client.login("alice", "pw");
        return client;
    }

    private static AttributeOperation title(Object to) {
        return new AttributeOperation(X, "title", "orig", to);
    }

    private static AttributeOperation subtitle(Object to) {
        return new AttributeOperation(X, "subtitle", null, to);
    }
}
