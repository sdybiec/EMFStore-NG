package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.TransportException;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Streaming checkout on the Jetty / Hessian deployment (spec §3.2): a {@link JettyHessianServer} mounts
 * a {@link SnapshotStreamServlet} beside its RPC servlet, and a {@link SnapshotStreamClient} streams the
 * whole project snapshot back as NDJSON — element-by-element, never one buffered body. This is the
 * bootstrap counterpart to {@link JettyHessianDeploymentTest} (which drives the RPC sync calls): here a
 * fresh client fetches the baseline it will then sync against. Verified result-identical to an in-process
 * checkout, carrying a large project, honoring a specific version, streaming over TLS, and mapping a
 * bad-project error cleanly before any bytes flow.
 */
class JettySnapshotStreamTest {

    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private RepositoryService service;
    private JettyHessianServer server;

    @BeforeEach
    void setUp() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private InMemoryProject projectOf(int n) {
        InMemoryProject p = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e" + i), "Node");
            e.setAttribute("name", "n" + i);
            p.addElement(e);
        }
        return p;
    }

    private URI checkoutEndpoint() {
        return URI.create("http://localhost:" + server.port() + JettyHessianServer.CHECKOUT_PATH);
    }

    @Test
    void streamedCheckoutEqualsInProcessCheckout() {
        service.share("proj", projectOf(4), log);
        server = new JettyHessianServer(service, 0).start();

        CheckoutResult inProcess = service.checkout("proj", Branch.DEFAULT);
        CheckoutResult streamed = new SnapshotStreamClient(checkoutEndpoint()).checkout("proj", Branch.DEFAULT);

        assertEquals(inProcess.version(), streamed.version());
        assertEquals(Branch.DEFAULT, streamed.branch());
        assertEquals(inProcess.project(), streamed.project()); // identical snapshot, over the wire
    }

    @Test
    void largeSnapshotStreamsBackInFull() {
        InMemoryProject big = projectOf(5_000); // streamed element-by-element, never one body
        service.share("proj", big, log);
        server = new JettyHessianServer(service, 0).start();

        CheckoutResult streamed = new SnapshotStreamClient(checkoutEndpoint()).checkout("proj", Branch.DEFAULT);
        assertEquals(big, streamed.project());
        assertEquals("n4999", streamed.project()
                .element(ModelElementId.fromString("e4999")).getAttribute("name"));
    }

    @Test
    void streamedCheckoutOfASpecificVersion() {
        VersionId v0 = service.share("proj", projectOf(2), log).id();
        ModelElementId e0 = ModelElementId.fromString("e0");
        service.commit("proj", Branch.DEFAULT, v0,
                new ChangePackage(List.of(new AttributeOperation(e0, "name", "n0", "renamed")), log), log);
        server = new JettyHessianServer(service, 0).start();

        // v0 streams the original state; the later rename is not present at that version.
        CheckoutResult atV0 = new SnapshotStreamClient(checkoutEndpoint()).checkoutVersion("proj", v0);
        assertEquals("n0", atV0.project().element(e0).getAttribute("name"));
    }

    @Test
    void snapshotAlsoStreamsOverTls() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        service.share("proj", projectOf(3), log);
        server = new JettyHessianServer(service, 0, tls).start();

        URI endpoint = URI.create("https://localhost:" + server.port() + JettyHessianServer.CHECKOUT_PATH);
        SnapshotStreamClient client = new SnapshotStreamClient(endpoint, HttpClient.newBuilder().sslContext(tls).build());
        assertEquals(service.checkout("proj", Branch.DEFAULT).project(), client.checkout("proj", Branch.DEFAULT).project());
    }

    @Test
    void unknownProjectFailsBeforeStreaming() {
        server = new JettyHessianServer(service, 0).start();
        SnapshotStreamClient client = new SnapshotStreamClient(checkoutEndpoint());
        assertThrows(TransportException.class, () -> client.checkout("no-such-project", Branch.DEFAULT));
    }
}
