package com.humanfactor.emf.repository.transport.hessian.client;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.RemoteEndpointProvider;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;

import javax.net.ssl.SSLContext;
import java.net.URI;
import java.net.http.HttpClient;

/**
 * Registers the Hessian binary-RPC wire as a client-side transport ({@code "HESSIAN"}) through the core
 * {@link RemoteEndpointProvider} SPI, so a {@code ServerInfo} can build an endpoint without the client tier
 * depending on this module. Discovered via {@code META-INF/services}.
 *
 * <p>Three things this has to get right, because the module ships two Hessian dialects and two server hosts, and
 * only one pairing is what {@code ServerLauncher} actually boots:
 *
 * <ul>
 *   <li><b>Dialect.</b> The endpoint is a {@link HessianRpcClient} — the interface-proxy dialect spoken by the
 *       {@code VellumHessianServlet} that {@code JettyHessianServer} mounts. Its sibling
 *       {@link RemoteRepositoryService} speaks the neutral-map envelope dialect of {@code HessianRepositoryServer}
 *       / {@code HybridRepositoryServer}, which the launcher never starts; pointing that client at a launched node
 *       fails inside the decoder, so the mismatch reads as a corrupt payload rather than a wrong client.</li>
 *   <li><b>Path.</b> The RPC servlet is mounted at {@link HessianPaths#RPC_PATH}, not at the context root, so the
 *       base URI alone reaches the container's 404 page. {@code ServerInfo.uri()} may also carry a repository
 *       segment ({@code https://host:port/main}) that means nothing on the Hessian port, so the path is
 *       <em>resolved from the root</em> rather than appended.</li>
 *   <li><b>TLS.</b> The Hessian port carries its own {@code vellum.hessian.tls.*} keystore — typically an
 *       internal-CA certificate that the JVM's default trust store does not trust. The caller's
 *       {@link SSLContext} is therefore the whole point of the argument, and it drives the RPC stack through a
 *       {@link JavaNetHessianConnectionFactory} rather than Hessian's own {@code URLConnection} one.</li>
 * </ul>
 *
 * <p>Note the SPI contract is {@link RepositoryEndpoint} — commit, head, changes and the {@code sync} lock. A
 * fresh workspace still needs its baseline from the checkout route ({@link HessianPaths#CHECKOUT_PATH}, served by
 * {@link SnapshotStreamClient}), which is outside this interface.
 */
public final class HessianRemoteEndpointProvider implements RemoteEndpointProvider {

    @Override
    public String protocol() {
        return "HESSIAN";
    }

    @Override
    public RepositoryEndpoint connect(URI base, SSLContext tls) {
        URI rpc = base.resolve(HessianPaths.RPC_PATH);
        return tls == null
                ? new HessianRpcClient(rpc)
                : new HessianRpcClient(rpc, HttpClient.newBuilder().sslContext(tls).build());
    }
}
