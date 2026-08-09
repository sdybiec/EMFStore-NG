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
import com.humanfactor.emf.repository.server.quota.CommitQuota;
import com.humanfactor.emf.repository.server.quota.IdentityQuota;
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryMetamodelTypeQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.quota.MetamodelTypeQuotaExceededException;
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
 * Per-metamodel-type quota round-tripping over the transport (spec §4.1, §13.2, §14.7): an exhausted
 * type budget maps to HTTP 402 with {@code X-Quota-Scope: metamodel-type}, so the client
 * reconstructs a {@link MetamodelTypeQuotaExceededException} — distinct from the other scopes over
 * the same status code. The disambiguation still routes an identity overrun to its own type.
 */
class MetamodelTypeQuotaTransportTest {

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

    private RepositoryHttpClient startWith(IdentityQuota identityQuota, CommitQuota metamodelTypeQuota) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(identityQuota)
                .withMetamodelTypeQuota(metamodelTypeQuota);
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

    private ChangePackage bookEdits(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "f" + i, null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    @Test
    void aTypeOverrunMapsBackToTheMetamodelTypeException() {
        // Generous identity budget, tight per-type budget → the type ceiling is what bites.
        RepositoryHttpClient client = startWith(
                InMemoryIdentityQuota.ofMaxOperations(100), InMemoryMetamodelTypeQuota.ofMaxOperations(3));
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(MetamodelTypeQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, bookEdits(4), log));
        assertThrows(MetamodelTypeQuotaExceededException.class,
                () -> client.commitStream("proj", Branch.DEFAULT, base, bookEdits(4), log, null));
    }

    @Test
    void anIdentityOverrunStillMapsBackToTheIdentityException() {
        RepositoryHttpClient client = startWith(
                InMemoryIdentityQuota.ofMaxOperations(3), InMemoryMetamodelTypeQuota.ofMaxOperations(100));
        VersionId base = client.share("proj", bookProject(), log);

        assertThrows(IdentityQuotaExceededException.class,
                () -> client.commit("proj", Branch.DEFAULT, base, bookEdits(4), log));
    }
}
