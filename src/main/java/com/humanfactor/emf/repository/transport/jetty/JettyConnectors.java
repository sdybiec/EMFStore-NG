package com.humanfactor.emf.repository.transport.jetty;

import org.eclipse.jetty.alpn.server.ALPNServerConnectionFactory;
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

/**
 * The one place an embedded-Jetty Vellum server builds its {@link ServerConnector}, so every Jetty binding —
 * the JSON servers ({@code Repository}/{@code Admin}/{@code EditView}) via {@link JettyHttpServer} and the
 * Hessian RPC servers ({@code JettyHessianServer}/{@code TransformedHessianServer}) — speaks the identical
 * wire protocols. That is <b>HTTP/2</b> alongside HTTP/1.1: over TLS, ALPN negotiates {@code h2} (defaulting
 * to HTTP/1.1 for clients that do not offer it); over cleartext, {@code h2c} (HTTP/2 over prior knowledge or
 * upgrade) beside HTTP/1.1.
 *
 * <p>Purely a connector factory — the caller owns the {@code Server}, adds the returned connector, and mounts
 * its own servlet(s). Jetty is {@code provided}/opt-in, so this class is only loaded when a deployer wires a
 * Jetty provider.
 */
public final class JettyConnectors {

    private JettyConnectors() {
    }

    /**
     * An HTTP/2-capable {@link ServerConnector} bound (once {@link ServerConnector#getLocalPort() started}) to
     * {@code port} — {@code 0} for an ephemeral port. When {@code sslContextFactory} is non-null the connector
     * serves HTTPS with ALPN {@code h2}/HTTP-1.1; when null it serves cleartext HTTP/1.1 plus {@code h2c}.
     */
    public static ServerConnector http2Connector(Server server, int port,
                                                  SslContextFactory.Server sslContextFactory) {
        HttpConfiguration httpConfig = new HttpConfiguration();
        HttpConnectionFactory http11 = new HttpConnectionFactory(httpConfig);
        ServerConnector connector;
        if (sslContextFactory != null) {
            // HTTPS: ALPN negotiates HTTP/2 (h2) or HTTP/1.1 over one TLS connector, defaulting to HTTP/1.1.
            SecureRequestCustomizer secure = new SecureRequestCustomizer();
            secure.setSniHostCheck(false); // self-signed / IP hosts (dev, internal) — leaf validation still applies
            httpConfig.addCustomizer(secure);
            HTTP2ServerConnectionFactory h2 = new HTTP2ServerConnectionFactory(httpConfig);
            ALPNServerConnectionFactory alpn = new ALPNServerConnectionFactory();
            alpn.setDefaultProtocol(http11.getProtocol());
            SslConnectionFactory ssl = new SslConnectionFactory(sslContextFactory, alpn.getProtocol());
            connector = new ServerConnector(server, ssl, alpn, h2, http11);
        } else {
            // Cleartext: HTTP/1.1 plus h2c (HTTP/2 over cleartext via upgrade or prior knowledge).
            HTTP2CServerConnectionFactory h2c = new HTTP2CServerConnectionFactory(httpConfig);
            connector = new ServerConnector(server, http11, h2c);
        }
        connector.setPort(port);
        return connector;
    }

    /** A Jetty {@link SslContextFactory.Server} around a fixed {@link SSLContext}. */
    public static SslContextFactory.Server sslFactory(SSLContext tls) {
        SslContextFactory.Server factory = new SslContextFactory.Server();
        factory.setSslContext(tls);
        return factory;
    }
}
