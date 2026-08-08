package com.humanfactor.emf.repository.transport.jetty;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;
import com.humanfactor.emf.repository.transport.RequestHandler;
import com.humanfactor.emf.repository.transport.TransportException;

import org.eclipse.jetty.alpn.server.ALPNServerConnectionFactory;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.http2.server.HTTP2CServerConnectionFactory;
import org.eclipse.jetty.http2.server.HTTP2ServerConnectionFactory;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import javax.net.ssl.SSLContext;
import java.time.Duration;

/**
 * An embedded <b>Jetty 12</b> ({@code jakarta.servlet} / EE10) host for a Vellum JSON server — the production
 * HTTP provider, opt-in beside the JDK {@code com.sun.net.httpserver} default. It serves any
 * {@link RequestHandler} ({@code RepositoryHttpServer::handle}, {@code AdminHttpServer::handle},
 * {@code EditViewHttpServer::handle}) through a {@link VellumServlet}, so the identical routing, streaming, and
 * error handling run on Jetty with none of the JDK provider's production limits — real per-connection timeouts,
 * proper TLS with rotation, and connector-level connection management.
 *
 * <p>Serves HTTPS when an {@link SSLContext} (or a {@link ReloadableSslContext}, for zero-downtime cert
 * rotation) is supplied — a Jetty {@link SslConnectionFactory} in front of HTTP/1.1 — and plaintext otherwise;
 * binds an ephemeral port when constructed with {@code 0} ({@link #port()} reports the chosen one). Jetty is a
 * {@code provided}, opt-in dependency: the JDK-only core never sees it unless a deployer wires this binding.
 */
public final class JettyHttpServer {

    private final Server server;
    private final ServerConnector connector;

    /** Plaintext (loopback / internal testing only). */
    public JettyHttpServer(RequestHandler handler, int port) {
        this(handler, port, (SslContextFactory.Server) null);
    }

    /** HTTPS with a fixed {@link SSLContext}. */
    public JettyHttpServer(RequestHandler handler, int port, SSLContext tls) {
        this(handler, port, sslFactory(tls));
    }

    /** HTTPS with a {@link ReloadableSslContext} — the connector hot-swaps its context on each rotation. */
    public JettyHttpServer(RequestHandler handler, int port, ReloadableSslContext tls) {
        this(handler, port, reloadableFactory(tls));
    }

    private JettyHttpServer(RequestHandler handler, int port, SslContextFactory.Server sslContextFactory) {
        this.server = new Server();
        HttpConfiguration httpConfig = new HttpConfiguration();
        HttpConnectionFactory http11 = new HttpConnectionFactory(httpConfig);
        if (sslContextFactory != null) {
            // HTTPS: ALPN negotiates HTTP/2 (h2) or HTTP/1.1 over one TLS connector, defaulting to HTTP/1.1.
            SecureRequestCustomizer secure = new SecureRequestCustomizer();
            secure.setSniHostCheck(false); // self-signed / IP hosts (dev, internal) — leaf validation still applies
            httpConfig.addCustomizer(secure);
            HTTP2ServerConnectionFactory h2 = new HTTP2ServerConnectionFactory(httpConfig);
            ALPNServerConnectionFactory alpn = new ALPNServerConnectionFactory();
            alpn.setDefaultProtocol(http11.getProtocol());
            SslConnectionFactory ssl = new SslConnectionFactory(sslContextFactory, alpn.getProtocol());
            this.connector = new ServerConnector(server, ssl, alpn, h2, http11);
        } else {
            // Cleartext: HTTP/1.1 plus h2c (HTTP/2 over cleartext via upgrade or prior knowledge).
            HTTP2CServerConnectionFactory h2c = new HTTP2CServerConnectionFactory(httpConfig);
            this.connector = new ServerConnector(server, http11, h2c);
        }
        connector.setPort(port);
        server.addConnector(connector);

        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new VellumServlet(handler), "/*");
        server.setHandler(context);
    }

    /**
     * Sets the per-connection idle timeout (the slow-client / slowloris backstop) — the real
     * {@code vellum.request.timeout} on Jetty, replacing the JDK provider's process-global
     * {@code sun.net.httpserver.maxReqTime} hack. A connection idle beyond this is closed. Must be called before
     * {@link #start()}.
     */
    public JettyHttpServer withRequestTimeout(Duration timeout) {
        connector.setIdleTimeout(timeout.toMillis());
        return this;
    }

    public JettyHttpServer start() {
        try {
            server.start();
        } catch (Exception e) {
            throw new TransportException("cannot start Jetty server", e);
        }
        return this;
    }

    public void stop() {
        try {
            server.stop();
        } catch (Exception e) {
            throw new TransportException("cannot stop Jetty server", e);
        }
    }

    /** The bound port (the ephemeral one when constructed with {@code 0}). */
    public int port() {
        return connector.getLocalPort();
    }

    private static SslContextFactory.Server sslFactory(SSLContext tls) {
        SslContextFactory.Server factory = new SslContextFactory.Server();
        factory.setSslContext(tls);
        return factory;
    }

    private static SslContextFactory.Server reloadableFactory(ReloadableSslContext tls) {
        SslContextFactory.Server factory = new SslContextFactory.Server();
        factory.setSslContext(tls.current());
        // Rotation: on reload, hot-swap the factory's context so the next handshake presents the new cert —
        // matching the JDK provider's per-handshake read, existing connections finish undisturbed.
        tls.onReload(next -> {
            try {
                factory.reload(f -> f.setSslContext(next));
            } catch (Exception e) {
                throw new TransportException("cannot reload Jetty TLS context", e);
            }
        });
        return factory;
    }
}
