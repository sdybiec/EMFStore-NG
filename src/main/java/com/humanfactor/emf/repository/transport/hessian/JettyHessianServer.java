package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.server.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import javax.net.ssl.SSLContext;

/**
 * An embedded <b>Jetty 12</b> ({@code jakarta.servlet} / EE10) host for the Hessian RPC endpoint
 * (spec §3.2, §14.7): it mounts a {@link VellumHessianServlet} — a Jakarta servlet around the
 * servlet-agnostic {@code HessianSkeleton} — at {@link #RPC_PATH}, so the same RPC core that runs on
 * the JDK {@code com.sun.net.httpserver} ({@link HessianRpcServer}) also runs inside a real Servlet 6
 * container. This is the "stand it up on Jetty" deployment of the RPC prototype.
 *
 * <p>Like the JDK transports it serves over HTTPS when an {@link SSLContext} is supplied (a Jetty
 * {@link SslConnectionFactory} in front of HTTP/1.1) and plaintext otherwise, and it binds an
 * ephemeral port when constructed with {@code 0} ({@link #port()} reports the chosen one). Any
 * {@code RepositoryEndpoint} client — {@link HessianRpcClient} over its own HTTP stack, or over a
 * TLS {@code java.net.http.HttpClient} via {@link JavaNetHessianConnectionFactory} — drives it
 * unchanged.
 */
public final class JettyHessianServer {

    /** The context path the RPC servlet is mounted at. */
    public static final String RPC_PATH = "/rpc";

    /** The context path the streaming-checkout servlet is mounted at (when the endpoint can serve snapshots). */
    public static final String CHECKOUT_PATH = "/checkout";

    private final Server server;
    private final ServerConnector connector;

    public JettyHessianServer(RepositoryEndpoint endpoint, int port) {
        this(endpoint, port, null);
    }

    /** Serves over HTTPS when {@code tls} is non-null (the production configuration), else plaintext. */
    public JettyHessianServer(RepositoryEndpoint endpoint, int port, SSLContext tls) {
        this.server = new Server();
        if (tls != null) {
            SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
            sslContextFactory.setSslContext(tls);
            this.connector = new ServerConnector(server,
                    new SslConnectionFactory(sslContextFactory, "http/1.1"), new HttpConnectionFactory());
        } else {
            this.connector = new ServerConnector(server, new HttpConnectionFactory());
        }
        connector.setPort(port);
        server.addConnector(connector);

        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new VellumHessianServlet(endpoint), RPC_PATH);
        // If the endpoint can also serve whole-project snapshots (a RepositoryService does), mount the
        // streaming-checkout servlet beside the RPC one, so a fresh client bootstraps its baseline over
        // the wire (at CHECKOUT_PATH) and syncs over RPC (at RPC_PATH) against the same host.
        if (endpoint instanceof SnapshotSource snapshots) {
            context.addServlet(new SnapshotStreamServlet(snapshots), CHECKOUT_PATH);
        }
        server.setHandler(context);
    }

    public JettyHessianServer start() {
        try {
            server.start();
        } catch (Exception e) {
            throw new TransportException("cannot start Jetty Hessian server", e);
        }
        return this;
    }

    public void stop() {
        try {
            server.stop();
        } catch (Exception e) {
            throw new TransportException("cannot stop Jetty Hessian server", e);
        }
    }

    /** The bound port (the ephemeral one when constructed with {@code 0}). */
    public int port() {
        return connector.getLocalPort();
    }
}
