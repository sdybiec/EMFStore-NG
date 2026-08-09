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
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Identity-keyed quota enforced end to end over the transport (spec §13.2, §14.7): a commit that
 * exceeds the caller's cumulative budget is rejected server-side and mapped to HTTP {@code 402},
 * which the client reconstructs as an {@link IdentityQuotaExceededException} — so a remote caller
 * hits the same quota it would in-process. Verified for both the buffered and the streamed
 * (NDJSON) commit paths.
 */
class IdentityQuotaTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "edit");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(3));
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient client() {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login("alice", "pw");
        return c;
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
    void overQuotaCommitMapsBackToTheQuotaException() {
        RepositoryHttpClient client = client();
        VersionId base = client.share("proj", bookProject(), log);

        VersionId v1 = client.commit("proj", Branch.DEFAULT, base, ops(2), log); // 2 of 3 ops used

        // The next commit needs 2 more but only 1 remains → 402 → IdentityQuotaExceededException.
        assertThrows(IdentityQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, v1, ops(2), log));

        // A commit that fits still succeeds over the wire.
        client.commit("proj", Branch.DEFAULT, v1, ops(1), log);
    }

    @Test
    void overQuotaStreamedCommitAlsoMapsBack() {
        RepositoryHttpClient client = client();
        VersionId base = client.share("proj", bookProject(), log);

        // Force the streaming (NDJSON) commit path with an over-budget package.
        assertThrows(IdentityQuotaExceededException.class,
                () -> client.commitStream("proj", Branch.DEFAULT, base, ops(4), log, null));

        // The rejected commit consumed no quota: a 3-op commit still fits.
        VersionId committed = client.commitStream("proj", Branch.DEFAULT, base, ops(3), log, null);
        assertEquals(committed, client.headOf("proj", Branch.DEFAULT));
    }
}
