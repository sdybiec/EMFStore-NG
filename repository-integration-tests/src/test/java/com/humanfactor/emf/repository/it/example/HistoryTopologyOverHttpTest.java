package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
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
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The M7 VersionSummary topology extension over HTTP: history rows now carry {@code previous} (and
 * {@code mergedFrom}), so the History Browser can draw parent edges without extra round-trips.
 */
class HistoryTopologyOverHttpTest {

    private static final ModelElementId X = ModelElementId.fromString("x");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private RepositoryHttpClient client;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        client = new RepositoryHttpClient(URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void historyRowsCarryParentLinks() {
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(X, "Thing"));
        VersionId v0 = client.share("P", initial, LOG);

        ChangePackage cp = new ChangePackage(List.of(new AttributeOperation(X, "name", null, "n1")), LOG);
        VersionId v1 = client.commit("P", Branch.DEFAULT, v0, cp, LOG, "alice").id();

        List<VersionSummary> history = client.history("P", Branch.DEFAULT);

        assertEquals(2, history.size());
        VersionSummary root = history.get(0);
        VersionSummary child = history.get(1);

        assertEquals(v0, root.id());
        assertTrue(root.isRoot(), "the shared root has no parent");
        assertNull(root.previous());

        assertEquals(v1, child.id());
        assertEquals(v0, child.previous(), "the second version's parent is the root");
        assertFalse(child.isMerge(), "a linear commit is not a merge");
    }
}
