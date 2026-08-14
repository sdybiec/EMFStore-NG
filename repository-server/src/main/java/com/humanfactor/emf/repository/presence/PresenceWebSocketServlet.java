package com.humanfactor.emf.repository.presence;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;

/**
 * Mounts the presence WebSocket endpoint at {@code /presence/{projectId}} (design note
 * {@code presence-websocket-channel.md}). On the upgrade handshake it resolves the {@code X-Session-Id} header and the
 * project from the path and asks the {@link PresenceAuthorizer} to READ-authorize the subscription; only an authorized
 * upgrade yields a {@link PresenceEndpoint}, otherwise the handshake is rejected with 403 and no socket is created.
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
    private final AtomicLong connectionIds = new AtomicLong();

    public PresenceWebSocketServlet(PresenceHub hub, PresenceAuthorizer authorizer, Duration idleTimeout) {
        this.hub = hub;
        this.authorizer = authorizer;
        this.idleTimeout = idleTimeout;
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        factory.setIdleTimeout(idleTimeout); // Jetty closes a silent socket → onClose → hub withdraw → client reconnect
        factory.setCreator((request, response) -> {
            String projectId = projectIdFrom(request.getRequestPath());
            if (projectId == null) {
                return null; // not a /presence/{id} path
            }
            String sessionId = request.getHeader(SESSION_HEADER);
            PresenceAuthorizer.Decision decision;
            try {
                decision = authorizer.authorize(sessionId, projectId);
            } catch (RuntimeException error) {
                decision = PresenceAuthorizer.Decision.unauthenticated(); // treat an auth error as a re-authable 401
            }
            switch (decision.outcome()) {
                case AUTHORIZED:
                    return new PresenceEndpoint(hub, projectId, decision.username(),
                            "c" + connectionIds.incrementAndGet());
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

    /** The project id in {@code /presence/{projectId}}, or {@code null} if the path is not that shape. */
    private static String projectIdFrom(String path) {
        if (path == null || !path.startsWith(PATH_PREFIX)) {
            return null;
        }
        String rest = path.substring(PATH_PREFIX.length());
        return rest.isEmpty() ? null : rest;
    }
}
