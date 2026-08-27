package com.humanfactor.emf.repository.presence;

import com.humanfactor.emf.repository.server.ChannelReauthorization;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;

/**
 * Mounts the presence WebSocket endpoint at {@code /presence/{projectId}} (design note
 * {@code presence-websocket-channel.md}). On the upgrade handshake it resolves the session and the project from the
 * request and asks the {@link PresenceAuthorizer} to READ-authorize the subscription; only an authorized upgrade
 * yields a {@link PresenceEndpoint}, otherwise the handshake is rejected (401 re-authable / 403 denied) and no socket
 * is created.
 *
 * <p>The session comes from the {@code X-Session-Id} header (RCP/CLI clients) or, when that is absent, a {@code ?ticket=}
 * query parameter redeemed through {@link StreamTicketResolver} — because a browser {@code WebSocket} cannot set request
 * headers (ADR 0015 phase 0.4). Cross-site WebSocket hijacking is refused at the handshake: a browser always sends an
 * {@code Origin}, and when present it must be same-origin (targets this server) or in the cross-origin allowlist; a
 * header-less (non-browser) client is unaffected.
 *
 * <p>Registered on the Jetty host beside the JSON servlet (a longer path-prefix, so it wins for {@code /presence/*});
 * the JDK-default {@code com.sun.net.httpserver} host has no WebSocket, so presence is a Jetty-only capability.
 */
public final class PresenceWebSocketServlet extends JettyWebSocketServlet {

    private static final long serialVersionUID = 1L;
    private static final String SESSION_HEADER = "X-Session-Id";
    private static final String PATH_PREFIX = "/presence/";

    private final transient PresenceHub hub;
    private final transient PresenceAuthorizer authorizer;
    private final transient Duration idleTimeout;
    private final transient Set<String> allowedOrigins;
    private final transient StreamTicketResolver ticketResolver;

    /** How often an open socket re-runs the handshake gate. Matches the client heartbeat: a check between beats
     *  cannot happen anyway, and this bounds the window in which a dead session still publishes presence. */
    private java.time.Duration reauthorizeEvery = java.time.Duration.ofSeconds(20);

    /**
     * Overrides how often an open socket re-runs the handshake gate — the window in which a session that expired,
     * was logged out or was revoked wholesale can still publish this user's presence and cursor. A revoked
     * <em>role</em> does not wait for this; the hub drops it at once. {@code ZERO} re-checks on every client frame.
     */
    public PresenceWebSocketServlet withReauthorizationInterval(java.time.Duration interval) {
        this.reauthorizeEvery = java.util.Objects.requireNonNull(interval, "interval");
        return this;
    }
    private final AtomicLong connectionIds = new AtomicLong();

    /** Header-auth only, same-origin: no browser ticket redemption and no allow-listed cross-origin upgrades. */
    public PresenceWebSocketServlet(PresenceHub hub, PresenceAuthorizer authorizer, Duration idleTimeout) {
        this(hub, authorizer, idleTimeout, Set.of(), StreamTicketResolver.NONE);
    }

    /**
     * @param allowedOrigins <em>cross-origin</em> browser {@code Origin}s permitted to upgrade (empty ⇒ only same-origin
     *                       browsers, which target this server, may upgrade; header-less non-browser clients are always
     *                       allowed).
     * @param ticketResolver redeems a {@code ?ticket=} to a session id when no {@code X-Session-Id} header is sent.
     */
    public PresenceWebSocketServlet(PresenceHub hub, PresenceAuthorizer authorizer, Duration idleTimeout,
            Set<String> allowedOrigins, StreamTicketResolver ticketResolver) {
        this.hub = hub;
        this.authorizer = authorizer;
        this.idleTimeout = idleTimeout;
        this.allowedOrigins = Set.copyOf(allowedOrigins);
        this.ticketResolver = ticketResolver;
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        factory.setIdleTimeout(idleTimeout); // Jetty closes a silent socket → onClose → hub withdraw → client reconnect
        factory.setCreator((request, response) -> {
            String projectId = projectIdFrom(request.getRequestPath());
            if (projectId == null) {
                return null; // not a /presence/{id} path
            }
            // Anti-CSWSH: a browser always sends Origin on a WS upgrade. A same-origin upgrade (Origin targets this very
            // server) is inherently safe and always allowed — including the desktop / server-serves-UI case, where the
            // server serves the SPA at its own origin with no cross-origin allowlist. A cross-origin Origin must be
            // allow-listed. A header-less client (RCP/CLI over java.net.http) sends no Origin and is unaffected.
            String origin = request.getHeader("Origin");
            if (origin != null && !isSameOrigin(origin, request.getHeader("Host")) && !allowedOrigins.contains(origin)) {
                response.sendForbidden("origin not allowed for presence"); // 403 — cross-site upgrade refused
                return null;
            }
            String sessionId = request.getHeader(SESSION_HEADER);
            if (sessionId == null || sessionId.isEmpty()) {
                // Browser WebSocket cannot set headers — fall back to a redeemed ?ticket= (ADR 0015 phase 0.4).
                List<String> ticket = request.getServletParameters().get("ticket");
                sessionId = ticketResolver.resolve(ticket == null || ticket.isEmpty() ? null : ticket.get(0), projectId)
                        .orElse(null);
            }
            PresenceAuthorizer.Decision decision;
            try {
                decision = authorizer.authorize(sessionId, projectId);
            } catch (RuntimeException error) {
                decision = PresenceAuthorizer.Decision.unauthenticated(); // treat an auth error as a re-authable 401
            }
            switch (decision.outcome()) {
                case AUTHORIZED:
                    // The same authorization, made repeatable: the socket re-runs it on the client's heartbeat so a
                    // session that dies after the handshake stops publishing this user's presence. Only an
                    // AUTHORIZED outcome keeps it — 401 and 403 both mean drop.
                    String live = sessionId;
                    return new PresenceEndpoint(hub, projectId, decision.username(),
                            "c" + connectionIds.incrementAndGet(),
                            new ChannelReauthorization(reauthorizeEvery, System::currentTimeMillis, () -> {
                                try {
                                    return authorizer.authorize(live, projectId).outcome()
                                            == PresenceAuthorizer.Outcome.AUTHORIZED;
                                } catch (RuntimeException error) {
                                    return false; // an auth error is not a licence to keep serving
                                }
                            }));
                case UNAUTHENTICATED:
                    response.sendError(401, "presence requires a valid session"); // client re-authenticates + retries
                    return null;
                case DENIED:
                default:
                    response.sendForbidden("presence requires READ on " + projectId); // 403 — client must not retry
                    return null;
            }
        });
    }

    /**
     * True when {@code origin} targets this very server — its authority (host:port) equals the request {@code Host}.
     * A same-origin WebSocket upgrade cannot be a cross-site forgery, so it is allowed even with an empty cross-origin
     * allowlist (the desktop / server-serves-UI case: the server serves the SPA at its own origin, so the browser's
     * {@code Origin} is that origin). Cross-origin upgrades still require an explicit allowlist entry.
     */
    private static boolean isSameOrigin(String origin, String host) {
        if (host == null || origin == null) {
            return false;
        }
        int schemeEnd = origin.indexOf("://");
        return schemeEnd >= 0 && origin.substring(schemeEnd + 3).equals(host);
    }

    /** The project id in {@code /presence/{projectId}}, or {@code null} if the path is not that shape. */
    private static String projectIdFrom(String path) {
        if (path == null || !path.startsWith(PATH_PREFIX)) {
            return null;
        }
        String rest = path.substring(PATH_PREFIX.length());
        return rest.isEmpty() ? null : rest;
    }
}
