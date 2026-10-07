package com.humanfactor.emf.repository.transport.jetty;

import com.humanfactor.emf.repository.resilience.ReloadableSslContext;
import com.humanfactor.emf.repository.transport.RequestHandler;
import com.humanfactor.emf.repository.transport.TransportException;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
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
 * <p>The connector comes from {@link JettyConnectors}, so every Jetty binding speaks the same protocols —
 * <b>HTTP/2</b> (h2 over TLS via ALPN, h2c over cleartext) alongside HTTP/1.1. Serves HTTPS when an
 * {@link SSLContext} (or a {@link ReloadableSslContext}, for zero-downtime cert rotation) is supplied and
 * plaintext otherwise; binds an ephemeral port when constructed with {@code 0} ({@link #port()} reports the
 * chosen one). Jetty is a {@code provided}, opt-in dependency: the JDK-only core never sees it unless a
 * deployer wires this binding.
 */
public final class JettyHttpServer {

    private final Server server;
    private final ServerConnector connector;
    private final ServletContextHandler context;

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
        this.connector = JettyConnectors.http2Connector(server, port, sslContextFactory);
        server.addConnector(connector);

        this.context = new ServletContextHandler("/");
        context.addServlet(new VellumServlet(handler), "/*");
        // Always in the chain, even at a zero stop timeout, so the drain is one code path rather than a branch
        // that can be wrong. Jetty asks Graceful components to finish on stop() and waits up to the server's
        // stop timeout, which withGracefulStopSeconds sets; at 0 it is a no-op and stop() severs as before.
        org.eclipse.jetty.server.handler.GracefulHandler graceful =
                new org.eclipse.jetty.server.handler.GracefulHandler();
        graceful.setHandler(context);
        server.setHandler(graceful);
    }

    /**
     * On {@link #stop()}, waits up to {@code seconds} for in-flight exchanges to finish before forcing
     * connections closed (PROD-04, spec §14.7) — the counterpart to
     * {@code RepositoryHttpServer.withGracefulStopSeconds} for the Jetty provider, which is the one the launcher
     * actually stops. Wiring the drain only on the JDK server would set it on a path no default deployment
     * takes: a knob that reads as configured and severs every request anyway.
     *
     * <p>{@code 0} (the default) stops immediately.
     */
    public JettyHttpServer withGracefulStopSeconds(int seconds) {
        if (seconds < 0) {
            throw new IllegalArgumentException("graceful stop seconds must be >= 0: " + seconds);
        }
        server.setStopTimeout(seconds * 1000L);
        return this;
    }

    /**
     * Mounts the presence WebSocket endpoint at {@code /presence/*} (design note
     * {@code presence-websocket-channel.md}), READ-gated by {@code authorizer}. Configures the Jetty WebSocket
     * container on this context so the upgrade handshake is served alongside the JSON servlet on the same port; the
     * longer {@code /presence/*} mapping wins over the {@code /*} JSON servlet for those paths. Must be called before
     * {@link #start()}. Presence is a Jetty-only capability — the JDK-default host has no WebSocket.
     */
    public JettyHttpServer withPresence(com.humanfactor.emf.repository.presence.PresenceHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer) {
        return withPresence(hub, authorizer, java.time.Duration.ofSeconds(60));
    }

    /** As {@link #withPresence(com.humanfactor.emf.repository.presence.PresenceHub,
     * com.humanfactor.emf.repository.presence.PresenceAuthorizer)}, with an explicit socket idle timeout (a silent
     * socket past this is closed, so the client reconnects). Tests use a short timeout to exercise the reconnect. */
    public JettyHttpServer withPresence(com.humanfactor.emf.repository.presence.PresenceHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout) {
        return withPresence(hub, authorizer, idleTimeout, java.util.Set.of(),
                com.humanfactor.emf.repository.presence.StreamTicketResolver.NONE);
    }

    /**
     * As {@link #withPresence(com.humanfactor.emf.repository.presence.PresenceHub,
     * com.humanfactor.emf.repository.presence.PresenceAuthorizer)}, enabling browser access (ADR 0015 phase 0.4):
     * {@code allowedOrigins} are the cross-origin {@code Origin}s permitted to upgrade (anti-CSWSH; header-less
     * non-browser clients are always allowed), and {@code ticketResolver} redeems a {@code ?ticket=} to a session when
     * the browser cannot send the {@code X-Session-Id} header. Uses the default 60s socket idle timeout.
     */
    public JettyHttpServer withPresence(com.humanfactor.emf.repository.presence.PresenceHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer,
            java.util.Set<String> allowedOrigins,
            com.humanfactor.emf.repository.presence.StreamTicketResolver ticketResolver) {
        return withPresence(hub, authorizer, java.time.Duration.ofSeconds(60), allowedOrigins, ticketResolver);
    }

    /** The core presence binding: explicit idle timeout plus the browser {@code allowedOrigins} / {@code ticketResolver}. */
    public JettyHttpServer withPresence(com.humanfactor.emf.repository.presence.PresenceHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout,
            java.util.Set<String> allowedOrigins,
            com.humanfactor.emf.repository.presence.StreamTicketResolver ticketResolver) {
        return withPresence(hub, authorizer, idleTimeout, allowedOrigins, ticketResolver,
                java.time.Duration.ofSeconds(20));
    }

    /**
     * As above, with an explicit <b>re-authorization interval</b>: how often an <em>open</em> socket re-runs the
     * handshake gate, which is the window in which a session that expired or was logged out can still publish this
     * user's presence. A revoked role does not wait for it — the hub drops that socket at once — so this covers only
     * what nothing can announce. Tests pass {@code ZERO} to check on every client frame.
     */
    public JettyHttpServer withPresence(com.humanfactor.emf.repository.presence.PresenceHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout,
            java.util.Set<String> allowedOrigins,
            com.humanfactor.emf.repository.presence.StreamTicketResolver ticketResolver,
            java.time.Duration reauthorizeEvery) {
        org.eclipse.jetty.ee10.websocket.server.config.JettyWebSocketServletContainerInitializer.configure(context, null);
        context.addServlet(
                new org.eclipse.jetty.ee10.servlet.ServletHolder(
                        new com.humanfactor.emf.repository.presence.PresenceWebSocketServlet(hub, authorizer,
                                idleTimeout, allowedOrigins, ticketResolver)
                                .withReauthorizationInterval(reauthorizeEvery)),
                "/presence/*");
        return this;
    }

    /**
     * Mounts the speculation WebSocket endpoint at {@code /speculation/*} (offline-client spec §10.6) — the channel
     * that carries a peer's <em>uncommitted</em> operations for preview, READ-gated by {@code authorizer}.
     *
     * <p>Separate from {@link #withPresence} on purpose, and not merely for tidiness: this is the one push channel in
     * the server that carries model content, so a deployment must be able to run presence without it. Mounting them
     * together would make "show me who else is here" and "fan out everyone's uncommitted edits" the same decision.
     * Jetty-only, like presence — the JDK-default host has no WebSocket. Must be called before {@link #start()}.
     */
    public JettyHttpServer withSpeculation(com.humanfactor.emf.repository.speculation.SpeculationHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer) {
        return withSpeculation(hub, authorizer, java.time.Duration.ofSeconds(60));
    }

    /** As above, with an explicit socket idle timeout (a silent socket past this is closed; tests use a short one). */
    public JettyHttpServer withSpeculation(com.humanfactor.emf.repository.speculation.SpeculationHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout) {
        return withSpeculation(hub, authorizer, idleTimeout, java.util.Set.of(),
                com.humanfactor.emf.repository.presence.StreamTicketResolver.NONE);
    }

    /** As above, enabling browser access: cross-origin {@code allowedOrigins} and {@code ?ticket=} redemption. */
    public JettyHttpServer withSpeculation(com.humanfactor.emf.repository.speculation.SpeculationHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout,
            java.util.Set<String> allowedOrigins,
            com.humanfactor.emf.repository.presence.StreamTicketResolver ticketResolver) {
        return withSpeculation(hub, authorizer, idleTimeout, allowedOrigins, ticketResolver,
                java.time.Duration.ofSeconds(20));
    }

    /** The core speculation binding, with an explicit re-authorization interval ({@code ZERO} checks every frame). */
    public JettyHttpServer withSpeculation(com.humanfactor.emf.repository.speculation.SpeculationHub hub,
            com.humanfactor.emf.repository.presence.PresenceAuthorizer authorizer, java.time.Duration idleTimeout,
            java.util.Set<String> allowedOrigins,
            com.humanfactor.emf.repository.presence.StreamTicketResolver ticketResolver,
            java.time.Duration reauthorizeEvery) {
        org.eclipse.jetty.ee10.websocket.server.config.JettyWebSocketServletContainerInitializer.configure(context, null);
        context.addServlet(
                new org.eclipse.jetty.ee10.servlet.ServletHolder(
                        new com.humanfactor.emf.repository.speculation.SpeculationWebSocketServlet(hub, authorizer,
                                idleTimeout, allowedOrigins, ticketResolver)
                                .withReauthorizationInterval(reauthorizeEvery)),
                "/speculation/*");
        return this;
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
        return JettyConnectors.sslFactory(tls);
    }

    private static SslContextFactory.Server reloadableFactory(ReloadableSslContext tls) {
        return JettyConnectors.reloadableSslFactory(tls);
    }
}
