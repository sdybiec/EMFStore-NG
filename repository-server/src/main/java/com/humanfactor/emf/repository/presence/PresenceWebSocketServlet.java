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
    private final AtomicLong connectionIds = new AtomicLong();

    public PresenceWebSocketServlet(PresenceHub hub, PresenceAuthorizer authorizer) {
        this.hub = hub;
        this.authorizer = authorizer;
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        factory.setIdleTimeout(Duration.ofSeconds(60)); // Jetty closes a dead socket → onClose → hub withdraw
        factory.setCreator((request, response) -> {
            String projectId = projectIdFrom(request.getRequestPath());
            if (projectId == null) {
                return null; // not a /presence/{id} path
            }
            String sessionId = request.getHeader(SESSION_HEADER);
            String username;
            try {
                username = authorizer.authorize(sessionId, projectId);
            } catch (RuntimeException denied) {
                username = null;
            }
            if (username == null) {
                response.sendForbidden("presence requires READ on " + projectId);
                return null;
            }
            return new PresenceEndpoint(hub, projectId, username, "c" + connectionIds.incrementAndGet());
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
