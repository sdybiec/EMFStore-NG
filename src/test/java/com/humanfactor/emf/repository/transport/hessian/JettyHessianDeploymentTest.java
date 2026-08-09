package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;

/**
 * The Hessian RPC endpoint <em>stood up on a real Jetty 12</em> ({@code jakarta.servlet}) container
 * (spec §3.2, §14.7): a {@link JettyHessianServer} mounts a {@link VellumHessianServlet} — the Jakarta
 * servlet wrapper around the servlet-agnostic {@code HessianSkeleton} — and an ordinary
 * {@link HessianRpcClient} drives it across real sockets, plaintext and over TLS. This proves the same
 * RPC core that runs on the JDK {@code com.sun.net.httpserver} ({@link HessianRpcTransportTest}) runs
 * unchanged inside a Servlet 6 container: the full raw domain taxonomy round-trips through the servlet,
 * and both the JDK and the {@code java.net.http}/TLS client stacks reach it.
 */
class JettyHessianDeploymentTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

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

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private List<AbstractOperation> fullTaxonomy() {
        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        ada.setAttribute("works", 7);
        return List.of(
                new AttributeOperation(book, "title", null, "EMF"),
                new CreateDeleteOperation(ada, false),
                new SingleReferenceOperation(book, "editor", null, author),
                new MultiReferenceOperation(book, "authors", true, 0, List.of(author)),
                new CompositeOperation(List.of(
                        new AttributeOperation(book, "subtitle", null, "v1"),
                        new AttributeOperation(book, "subtitle", "v1", "v2"))));
    }

    @Test
    void theRawDomainTaxonomyRoundTripsThroughAJakartaServletOnJetty12() {
        server = new JettyHessianServer(service, 0).start();
        HessianRpcClient client = new HessianRpcClient(
                URI.create("http://localhost:" + server.port() + JettyHessianServer.RPC_PATH));

        VersionId base = service.share("proj", bookProject(), log).id();
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));

        LockToken token = client.acquireLock("proj", "alice"); // record arg + return through the servlet
        client.releaseLock("proj", token);

        List<AbstractOperation> ops = fullTaxonomy();
        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, "alice");
        assertEquals(1, v1.sequence());
        assertEquals(v1.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(ops, client.getChanges("proj", base, v1.id())); // raw graph survived the servlet
    }

    @Test
    void theJakartaServletAlsoServesOverTls() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                java.nio.file.Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        server = new JettyHessianServer(service, 0, tls).start();

        URI rpc = URI.create("https://localhost:" + server.port() + JettyHessianServer.RPC_PATH);
        // RPC over the TLS java.net.http stack (JavaNetHessianConnectionFactory), same handshake as streaming.
        HessianRpcClient client = new HessianRpcClient(rpc, HttpClient.newBuilder().sslContext(tls).build());

        VersionId base = service.share("proj", bookProject(), log).id();
        List<AbstractOperation> ops = fullTaxonomy();
        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, "alice");

        assertEquals(v1.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(ops, client.getChanges("proj", base, v1.id()));
    }

    @Test
    void theCleartextConnectorNegotiatesHttp2OverH2c() throws Exception {
        server = new JettyHessianServer(service, 0).start();
        // The default HTTP/2 client upgrades the cleartext connection to h2c against Jetty's HTTP/2 connector —
        // the same connector the JSON servers use, now shared by the Hessian binding.
        HttpClient h2 = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2).build();
        var request = java.net.http.HttpRequest.newBuilder(
                URI.create("http://localhost:" + server.port() + JettyHessianServer.RPC_PATH)).GET().build();
        var response = h2.send(request, java.net.http.HttpResponse.BodyHandlers.discarding());

        assertEquals(HttpClient.Version.HTTP_2, response.version(), "h2c negotiated over cleartext");
    }

    @Test
    void theTlsConnectorNegotiatesHttp2ByAlpn() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                java.nio.file.Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        server = new JettyHessianServer(service, 0, tls).start();

        HttpClient h2 = HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_2).build();
        var request = java.net.http.HttpRequest.newBuilder(
                URI.create("https://localhost:" + server.port() + JettyHessianServer.RPC_PATH)).GET().build();
        var response = h2.send(request, java.net.http.HttpResponse.BodyHandlers.discarding());

        assertEquals(HttpClient.Version.HTTP_2, response.version(), "ALPN negotiated HTTP/2 over TLS");
    }
}
