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
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.quota.WindowedCommitQuota;
import com.humanfactor.emf.repository.api.quota.WindowedQuotaExceededException;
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
 * Time-window quota round-tripping over the transport (spec §13.2, §14.7): an exhausted window
 * budget maps to HTTP 402 with {@code X-Quota-Scope: window}, so the client reconstructs a
 * {@link WindowedQuotaExceededException} — distinct from the subject scopes over the same status
 * code. The disambiguation still routes an identity overrun to its own type.
 */
class WindowedQuotaTransportTest {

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

    private RepositoryHttpClient startWith(long identityMaxOps, long windowMaxOps) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(identityMaxOps))
                .withWindowedQuota(WindowedCommitQuota.ofMaxOperationsPerWindow(windowMaxOps, 3_600_000));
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
    void aWindowOverrunMapsBackToTheWindowedException() {
        // Generous identity budget, tight window budget → the window ceiling is what bites.
        RepositoryHttpClient client = startWith(100, 3);
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(WindowedQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, ops(4), log));
        assertThrows(WindowedQuotaExceededException.class,
                () -> client.commitStream("proj", Branch.DEFAULT, base, ops(4), log, null));
    }

    @Test
    void anIdentityOverrunStillMapsBackToTheIdentityException() {
        // Tight identity budget, generous window budget → the identity cap is what bites.
        RepositoryHttpClient client = startWith(3, 100);
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(IdentityQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, ops(4), log));
    }
}
