package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.jetty.JettyConnectors;
import com.humanfactor.emf.repository.api.MetamodelEndpoint;
import com.humanfactor.emf.repository.api.ProjectManagementEndpoint;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;

import javax.net.ssl.SSLContext;

/**
 * An embedded <b>Jetty 12</b> ({@code jakarta.servlet} / EE10) host for the Hessian RPC endpoint
 * (spec §3.2, §14.7): it mounts a {@link VellumHessianServlet} — a Jakarta servlet around the
 * servlet-agnostic {@code HessianSkeleton} — at {@link #RPC_PATH}, so the same RPC core that runs on
 * the JDK {@code com.sun.net.httpserver} ({@link HessianRpcServer}) also runs inside a real Servlet 6
 * container. This is the "stand it up on Jetty" deployment of the RPC prototype.
 *
 * <p>The connector is built by {@link JettyConnectors}, the same one the JSON servers use, so it speaks
 * <b>HTTP/2</b> (h2 over TLS via ALPN, h2c over cleartext) alongside HTTP/1.1. It serves over HTTPS when an
 * {@link SSLContext} is supplied and plaintext otherwise, and it binds an ephemeral port when constructed
 * with {@code 0} ({@link #port()} reports the chosen one). Any
 * {@code RepositoryEndpoint} client — {@link HessianRpcClient} over its own HTTP stack, or over a
 * TLS {@code java.net.http.HttpClient} via {@link JavaNetHessianConnectionFactory} — drives it
 * unchanged.
 */
public final class JettyHessianServer {

    /** The context path the RPC servlet is mounted at. */
    public static final String RPC_PATH = HessianPaths.RPC_PATH;

    /** The context path the streaming-checkout servlet is mounted at (when the endpoint can serve snapshots). */
    public static final String CHECKOUT_PATH = HessianPaths.CHECKOUT_PATH;

    /** The context path the project-management RPC servlet is mounted at. */
    public static final String RPC_PROJECTS_PATH = HessianPaths.RPC_PROJECTS_PATH;

    /** The context path the metamodel/catalog RPC servlet is mounted at. */
    public static final String RPC_METAMODELS_PATH = HessianPaths.RPC_METAMODELS_PATH;

    /** The context path a streamed commit is posted to. */
    public static final String COMMIT_STREAM_PATH = HessianPaths.COMMIT_STREAM_PATH;

    /** The context path a change set is streamed from. */
    public static final String CHANGES_STREAM_PATH = HessianPaths.CHANGES_STREAM_PATH;

    private final Server server;
    private final ServerConnector connector;

    public JettyHessianServer(RepositoryEndpoint endpoint, int port) {
        this(endpoint, port, null);
    }

    /**
     * Serves one endpoint to every caller, <b>unauthenticated</b> — see {@link EndpointResolver#fixed}. For an
     * embedding where the socket is not a trust boundary; a node's Hessian port uses the resolver constructor.
     */
    public JettyHessianServer(RepositoryEndpoint endpoint, int port, SSLContext tls) {
        this(EndpointResolver.fixed(endpoint), EmbeddedServerPolicy.none(), port,
                tls == null ? null : new ReloadableSslContext(tls), endpoint instanceof SnapshotSource);
    }

    public JettyHessianServer(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port) {
        this(endpoints, policy, port, (ReloadableSslContext) null);
    }

    /**
     * Serves each caller the endpoint their credential earns, under {@code policy}'s edge controls, over HTTPS
     * when {@code tls} is non-null (the production configuration) and plaintext otherwise.
     */
    public JettyHessianServer(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port, SSLContext tls) {
        this(endpoints, policy, port, tls == null ? null : new ReloadableSslContext(tls), true);
    }

    /** Serves over HTTPS with a rotatable certificate: a reload swaps what the next handshake presents. */
    public JettyHessianServer(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port,
                              ReloadableSslContext tls) {
        this(endpoints, policy, port, tls, true);
    }

    /**
     * @param mountCheckout whether to mount the streaming-checkout route beside the RPC one, so a fresh client
     *     bootstraps its baseline over the wire (at {@link #CHECKOUT_PATH}) and syncs over RPC (at
     *     {@link #RPC_PATH}) against the same host. It cannot be decided by asking the endpoint when there is no
     *     endpoint until a request arrives, so a resolver-backed server always mounts it and the servlet answers
     *     {@code 501} if what a credential resolves to turns out to serve no snapshots.
     */
    private JettyHessianServer(EndpointResolver endpoints, EmbeddedServerPolicy policy, int port,
                               ReloadableSslContext tls, boolean mountCheckout) {
        this.server = new Server();
        this.connector = JettyConnectors.http2Connector(
                server, port, tls == null ? null : JettyConnectors.reloadableSslFactory(tls));
        // The two connection-level edge controls, from the same policy that carries the request-level ones.
        // Without these the port ran on Jetty's own defaults while vellum.request.timeout and vellum.drain.timeout
        // configured the other two ports — a knob that looks set and is not, which is worse than an absent one.
        if (policy.requestTimeout() != null) {
            connector.setIdleTimeout(policy.requestTimeout().toMillis());
        }
        // A stop with no timeout severs whatever is in flight. This port is stopped FIRST on shutdown, so it is
        // the one most likely to be mid-commit when the drain begins.
        server.setStopTimeout(Math.max(0L, policy.drainTimeoutSeconds() * 1000L));
        server.addConnector(connector);

        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new VellumHessianServlet(endpoints, policy, RepositoryEndpoint.class), RPC_PATH);
        if (mountCheckout) {
            context.addServlet(new SnapshotStreamServlet(endpoints, policy), CHECKOUT_PATH);
            // The wider surfaces ride the same mount condition as checkout: both are things a bare
            // RepositoryEndpoint embedding does not serve, and a resolver-backed node serves all of them.
            context.addServlet(new VellumHessianServlet(endpoints, policy, ProjectManagementEndpoint.class),
                    RPC_PROJECTS_PATH);
            context.addServlet(new VellumHessianServlet(endpoints, policy, MetamodelEndpoint.class),
                    RPC_METAMODELS_PATH);
            // The two streaming routes, which is what makes a large commit or change set move one bounded frame
            // at a time rather than as one buffered object graph. They ride the same mount condition as the rest:
            // a bare RepositoryEndpoint embedding does not serve them, a resolver-backed node serves all of them.
            context.addServlet(new HessianStreamServlet(endpoints, policy, HessianStreamServlet.Route.COMMIT),
                    COMMIT_STREAM_PATH);
            context.addServlet(new HessianStreamServlet(endpoints, policy, HessianStreamServlet.Route.CHANGES),
                    CHANGES_STREAM_PATH);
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
