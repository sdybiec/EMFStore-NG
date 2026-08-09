package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.transport.hessian.client.HybridRepositoryClient;
import com.humanfactor.emf.repository.transport.hessian.server.HybridRepositoryServer;

/**
 * The hybrid transport over TLS (spec §14.7): a {@link HybridRepositoryServer} bound over HTTPS
 * (self-signed cert from a test keystore) with a {@link HybridRepositoryClient} that drives <em>both</em>
 * wires through one {@link SSLContext}-backed {@code HttpClient} — the streaming paths natively, and
 * the RPC path via {@code JavaNetHessianConnectionFactory}. So Hessian RPC and framed streaming ride
 * the same TLS, and an untrusting client is refused at the handshake.
 */
class HybridTlsTransportTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

    private SSLContext tls;
    private RepositoryService service;
    private HybridRepositoryServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                java.nio.file.Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new HybridRepositoryServer(service, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(book, "f" + i, null, "v" + i));
        }
        return new ChangePackage(list, log);
    }

    @Test
    void bothTheRpcAndStreamingWiresRunOverTls() {
        assertEquals("https", baseUri.getScheme());
        HybridRepositoryClient client = new HybridRepositoryClient(baseUri, tls).withStreamThreshold(2);

        VersionId base = service.share("proj", bookProject(), log).id();
        assertEquals(base, client.headOf("proj", Branch.DEFAULT)); // RPC over TLS

        Version v1 = client.commit("proj", Branch.DEFAULT, base, ops(1), log, "alice"); // RPC over TLS
        assertEquals("rpc", client.lastCommitTransport());

        Version v2 = client.commit("proj", Branch.DEFAULT, v1.id(), ops(3), log, "alice"); // streamed over TLS
        assertEquals("stream", client.lastCommitTransport());

        // getChanges streams the change set back over TLS.
        assertEquals(ops(3).operations(), client.getChanges("proj", v1.id(), v2.id()));
    }

    @Test
    void anUntrustingClientIsRefusedAtTheHandshake() {
        // A client without the self-signed cert in its trust store cannot complete the TLS handshake.
        HybridRepositoryClient untrusting = new HybridRepositoryClient(baseUri); // default HttpClient
        assertThrows(RuntimeException.class, () -> untrusting.headOf("proj", Branch.DEFAULT));
    }
}
