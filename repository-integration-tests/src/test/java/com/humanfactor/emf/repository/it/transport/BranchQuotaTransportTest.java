package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.api.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryBranchQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.api.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Per-branch quota round-tripping over the transport (spec §13.2, §14.7): an exhausted branch budget
 * maps to HTTP 402 with {@code X-Quota-Scope: branch}, so the client reconstructs a
 * {@link BranchQuotaExceededException} — distinct from the identity, tenant, and project scopes over
 * the same status code. The disambiguation still routes a project overrun to its own type.
 */
class BranchQuotaTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient startWith(CommitQuota projectQuota, CommitQuota branchQuota) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withProjectQuota(projectQuota)
                .withBranchQuota(branchQuota);
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login("alice", "pw");
        return client;
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "title", null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    @Test
    void aBranchOverrunMapsBackToTheBranchException() {
        // Generous project budget, tight branch budget → the branch ceiling is what bites.
        RepositoryHttpClient client = startWith(
                InMemoryProjectQuota.ofMaxOperations(100), InMemoryBranchQuota.ofMaxOperations(3));
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(BranchQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, ops(4), log));
        assertThrows(BranchQuotaExceededException.class,
                () -> client.commitStream("proj", Branch.DEFAULT, base, ops(4), log, null));
    }

    @Test
    void aProjectOverrunStillMapsBackToTheProjectException() {
        // Tight project budget, generous branch budget → the project cap is what bites.
        RepositoryHttpClient client = startWith(
                InMemoryProjectQuota.ofMaxOperations(3), InMemoryBranchQuota.ofMaxOperations(100));
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(ProjectQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, ops(4), log));
    }
}
