package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.TransformedHessianServer;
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
import com.humanfactor.emf.repository.transport.Tls;

import com.caucho.hessian.server.HessianSkeleton;
import javax.net.ssl.SSLContext;
import org.eclipse.transformer.Transformer;
import org.eclipse.transformer.cli.JakartaTransformerCLI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The <em>alternative</em> Jetty 12 deployment (spec §3.2): Caucho's own
 * {@code com.caucho.hessian.server.HessianServlet}, ported {@code javax}→{@code jakarta} by the Eclipse
 * Transformer, mounted on Jetty by {@link TransformedHessianServer} and driven by an ordinary
 * {@link HessianRpcClient}. This proves the transformed servlet is not just loadable
 * ({@link HessianJakartaTransformTest}) but actually <em>serves</em> the full raw-domain taxonomy —
 * over its child-first classloader, with our injected domain serializers — exactly like the
 * skeleton-wrapping {@link JettyHessianDeploymentTest}, plaintext and over TLS.
 */
class TransformedHessianDeploymentTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

    private RepositoryService service;
    private TransformedHessianServer server;
    private Path transformedJar;

    @BeforeEach
    void setUp(@TempDir Path work) throws Exception {
        service = new RepositoryService(new InMemoryPersistenceProvider());
        transformedJar = transformHessianToJakarta(work.resolve("hessian-jakarta.jar"));
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    /** Runs the Eclipse Transformer (embedded, no System.exit) over the Hessian jar on the classpath. */
    private static Path transformHessianToJakarta(Path out) throws Exception {
        Path hessianJar = Path.of(HessianSkeleton.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        ByteArrayOutputStream quiet = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(quiet, true, StandardCharsets.UTF_8)) {
            Transformer.ResultCode rc = new JakartaTransformerCLI(
                    sink, sink, hessianJar.toString(), out.toString(), "-o").run();
            assertEquals(Transformer.ResultCode.SUCCESS_RC, rc, quiet.toString(StandardCharsets.UTF_8));
        }
        return out;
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
    void cauchosTransformedServletServesTheRawDomainTaxonomyOnJetty12() {
        server = new TransformedHessianServer(service, 0, transformedJar).start();
        HessianRpcClient client = new HessianRpcClient(
                URI.create("http://localhost:" + server.port() + TransformedHessianServer.RPC_PATH));

        VersionId base = service.share("proj", bookProject(), log).id();
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));

        LockToken token = client.acquireLock("proj", "alice");
        client.releaseLock("proj", token);

        List<AbstractOperation> ops = fullTaxonomy();
        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, "alice");
        assertEquals(1, v1.sequence());
        assertEquals(v1.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(ops, client.getChanges("proj", base, v1.id())); // raw graph through Caucho's servlet
    }

    @Test
    void cauchosTransformedServletAlsoServesOverTls() throws Exception {
        SSLContext tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()),
                "changeit".toCharArray());
        server = new TransformedHessianServer(service, 0, transformedJar, tls).start();

        URI rpc = URI.create("https://localhost:" + server.port() + TransformedHessianServer.RPC_PATH);
        HessianRpcClient client = new HessianRpcClient(rpc, HttpClient.newBuilder().sslContext(tls).build());

        VersionId base = service.share("proj", bookProject(), log).id();
        List<AbstractOperation> ops = fullTaxonomy();
        Version v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, "alice");

        assertEquals(v1.id(), client.headOf("proj", Branch.DEFAULT));
        assertEquals(ops, client.getChanges("proj", base, v1.id()));
    }
}
