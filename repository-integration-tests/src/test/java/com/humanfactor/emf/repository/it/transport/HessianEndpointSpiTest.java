package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.transport.RemoteEndpointProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The documented client route onto the Hessian port — {@code ServerInfo(…, Protocol.HESSIAN).endpoint()},
 * resolved through the {@code RemoteEndpointProvider} SPI — drives a node that {@link ServerLauncher} actually
 * booted.
 *
 * <p>This is the test that was missing. {@code ServerInfoTest} asserted only the <em>type</em> of the object the
 * switch returns, and a constructed Hessian proxy connects to nothing, so the route type-checked and passed while
 * being unreachable three ways at once: it built the neutral-map client for a port serving the RPC dialect, aimed
 * it at the context root rather than {@link HessianPaths#RPC_PATH}, and dropped the caller's {@link SSLContext} on
 * the floor — which matters precisely because the Hessian port carries its own (typically internal-CA) keystore.
 * A passing type assertion and an endpoint nothing can reach are the same observation; only traffic separates
 * them, so every case here moves a real version across the wire.
 *
 * @see com.humanfactor.emf.repository.it.launch.ServerLauncherTest the port's server half (bind, TLS, sharing)
 */
class HessianEndpointSpiTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    @Test
    void theSpiCarriesABindingForTheHessianProtocol() {
        assertTrue(ServiceLoader.load(RemoteEndpointProvider.class).stream()
                        .map(ServiceLoader.Provider::get)
                        .anyMatch(p -> "HESSIAN".equals(p.protocol())),
                "repository-transport-hessian is on the classpath but registers no HESSIAN binding");
    }

    /**
     * The plaintext route: the endpoint the SPI hands back reads a version it did not commit and could not have
     * invented — one another client put on the server through the JSON port — and then commits one of its own
     * that the JSON port reads back. Both directions, so neither a read-only stub nor a write into the void
     * would pass.
     */
    @Test
    void theSpiEndpointReachesALaunchedHessianPort() {
        try (ServerLauncher.Node node = ServerLauncher.launch(hessianNode(null, null))) {
            RepositoryHttpClient json = jsonClient(node);
            String session = json.login("admin", "admin");
            VersionId v0 = json.share("lib", library(), LOG);

            // The SPI has no credential parameter, on either protocol — the session is bound afterwards, the
            // way ConnectionProvider.httpDefault() binds it on the JSON client.
            RepositoryEndpoint hessian = hessianBinding()
                    .connect(URI.create("http://localhost:" + node.hessianPort()), null);

            // Bound through a pattern match rather than a cast, and that is not defensive noise. The port is
            // guarded, so the round trip below cannot pass unless the endpoint speaks the right dialect, at
            // the right path, carrying a session — one assertion covering all three, made by the wire. A cast
            // would pre-empt it: a binding that returned the wrong dialect would die here on the type, and
            // this test would be certifying `instanceof` — which ServerInfoTest already does, without a
            // server — while its name and its manifest row claim it certifies the wire.
            if (hessian instanceof HessianRpcClient rpc) {
                rpc.useSession(session);
            }

            assertEquals(v0, hessian.headOf("lib", Branch.DEFAULT), "the SPI endpoint reads the shared head");

            Version v1 = hessian.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "admin");
            assertNotEquals(v0, v1.id());
            assertEquals(v1.id(), json.headOf("lib", Branch.DEFAULT),
                    "the commit the SPI endpoint took is the one the JSON port serves");
        }
    }

    /**
     * The full documented route over TLS: {@code ServerInfo(…, HESSIAN).endpoint(tls)}, whose {@code uri()} is
     * {@code https://} and carries a repository segment the Hessian port knows nothing about.
     *
     * <p>The control is the second half — the same {@code ServerInfo} through {@link ServerInfo#endpoint()}, which
     * uses the JVM's <em>default</em> trust store. It must fail. Without it, a client that had quietly stopped
     * verifying certificates would pass this test just as happily as one that honours the supplied context, and
     * the assertion would be measuring reachability while claiming to measure TLS.
     */
    @Test
    void theSpiEndpointHonoursTheSuppliedSslContextAndIgnoresTheRepositorySegment() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        try (ServerLauncher.Node node = ServerLauncher.launch(
                hessianNode(keystore.toString(), "changeit"))) {

            RepositoryHttpClient json = jsonClient(node); // the JSON ports stay plaintext here
            String session = json.login("admin", "admin");
            VersionId v0 = json.share("lib", library(), LOG);

            // "main" is a repository segment on the JSON side; on the Hessian port only /rpc exists, so the
            // endpoint has to resolve the RPC path from the root rather than append it.
            ServerInfo server = new ServerInfo("h", "localhost", node.hessianPort(), Protocol.HESSIAN, "main");
            assertEquals(URI.create("https://localhost:" + node.hessianPort() + "/main"), server.uri());

            SSLContext tls = Tls.fromKeyStore(keystore, "changeit".toCharArray());
            RepositoryEndpoint endpoint = server.endpoint(tls);
            ((HessianRpcClient) endpoint).useSession(session);
            assertEquals(v0, endpoint.headOf("lib", Branch.DEFAULT));

            // Control: the same route without that context cannot trust the port's internal-CA certificate. It
            // fails in the handshake, before any session is offered, so a valid one would not save it — which
            // is what keeps this an assertion about TLS rather than about the guard added around it.
            RepositoryEndpoint untrusting = server.endpoint();
            ((HessianRpcClient) untrusting).useSession(session);
            assertThrows(Exception.class, () -> untrusting.headOf("lib", Branch.DEFAULT),
                    "the default trust store must not accept the Hessian port's own certificate");
        }
    }

    // ---- helpers ---------------------------------------------------------------

    private static RemoteEndpointProvider hessianBinding() {
        return ServiceLoader.load(RemoteEndpointProvider.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(p -> "HESSIAN".equals(p.protocol()))
                .findFirst()
                .orElseThrow();
    }

    /** A standalone node with an ephemeral Hessian port beside the two (plaintext) JSON ports. */
    private static ServerLauncher.Config hessianNode(String tlsKeystore, String tlsPassword) {
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, tlsKeystore, tlsPassword, 10, null);
    }

    private static RepositoryHttpClient jsonClient(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }

    private static ChangePackage book(String id) {
        List<AbstractOperation> ops = List.of(new CreateDeleteOperation(
                ModelElement.create(ModelElementId.fromString(id), "Book"), false));
        return new ChangePackage(ops, LOG);
    }
}
