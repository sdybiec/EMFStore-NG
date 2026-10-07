package com.humanfactor.emf.repository.speculation;

import com.humanfactor.emf.repository.presence.PresenceAuthorizer;
import com.humanfactor.emf.repository.presence.StreamTicketResolver;
import com.humanfactor.emf.repository.server.ChannelReauthorization;
import com.humanfactor.emf.repository.server.ChannelUpgradeGate;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServlet;
import org.eclipse.jetty.ee10.websocket.server.JettyWebSocketServletFactory;

/**
 * Mounts the speculation WebSocket endpoint at {@code /speculation/{projectId}} (offline-client spec §10.6). On the
 * upgrade handshake it resolves the session and the project, asks the authorizer to READ-authorize the subscription,
 * and only then creates a {@link SpeculationEndpoint}; otherwise the handshake is rejected (401 re-authable / 403
 * denied) and no socket is created.
 *
 * <h2>READ is the right gate, and it is the same gate</h2>
 * An uncommitted operation is model content, so the question "may this user see it?" is the question a checkout asks,
 * and the answer is READ on the project — not WRITE, which is about changing the project rather than seeing it. Using
 * the identical gate as presence and the version-event stream is deliberate: a third, bespoke rule for the one channel
 * that carries content would be the rule most worth getting right and the least exercised.
 *
 * <p>The authorizer and ticket resolver are reused from the presence package rather than re-declared. The types are
 * named for the channel they were written for, while their substance — "READ-gate a project subscription at a
 * WebSocket handshake", "redeem a browser's {@code ?ticket=} to a session" — is channel-neutral, and one production
 * binding ({@code RepositoryPresenceAuthorizer}, unit-tested over the real login/ACL/revoke stack) then serves both
 * sockets. Renaming them to match was declined: it would churn a shipped API surface, its design note and two sample
 * tours to fix a name, and leave the same code doing the same thing.
 *
 * <p>The session comes from the {@code X-Session-Id} header (RCP/CLI clients) or, when that is absent, a
 * {@code ?ticket=} query parameter (ADR 0015 phase 0.4 — a browser {@code WebSocket} cannot set request headers).
 * Cross-site WebSocket hijacking is refused at the handshake by {@link ChannelUpgradeGate}, the same check the
 * presence socket makes.
 */
public final class SpeculationWebSocketServlet extends JettyWebSocketServlet {

    private static final long serialVersionUID = 1L;
    private static final String SESSION_HEADER = "X-Session-Id";
    private static final String PATH_PREFIX = "/speculation/";

    /**
     * The container's own text-frame limit, set deliberately <b>above</b> {@link SpeculationEndpoint#MAX_FRAME_CHARS}.
     *
     * <p>Both caps exist and they are not redundant. The application cap is the one that
     * {@linkplain SpeculationHub.Registration#refuse fails closed} — it tells the peers to drop the preview, which is
     * the whole discipline of this channel. A container rejection happens before any application code runs, so it
     * cannot say anything to anyone; if the two were equal, the container would win the race on every oversize frame
     * and the peers would be left silently stale. Giving the application cap room to fire first makes the container's
     * the backstop it should be: an absurd frame is refused without being buffered.
     */
    static final int CONTAINER_MAX_FRAME_CHARS = 4 * SpeculationEndpoint.MAX_FRAME_CHARS;

    private final transient SpeculationHub hub;
    private final transient PresenceAuthorizer authorizer;
    private final transient Duration idleTimeout;
    private final transient Set<String> allowedOrigins;
    private final transient StreamTicketResolver ticketResolver;
    private final AtomicLong connectionIds = new AtomicLong();

    /** How often an open socket re-runs the handshake gate; matches the presence socket's default. */
    private Duration reauthorizeEvery = Duration.ofSeconds(20);

    /** Header-auth only, same-origin: no browser ticket redemption and no allow-listed cross-origin upgrades. */
    public SpeculationWebSocketServlet(SpeculationHub hub, PresenceAuthorizer authorizer, Duration idleTimeout) {
        this(hub, authorizer, idleTimeout, Set.of(), StreamTicketResolver.NONE);
    }

    public SpeculationWebSocketServlet(SpeculationHub hub, PresenceAuthorizer authorizer, Duration idleTimeout,
            Set<String> allowedOrigins, StreamTicketResolver ticketResolver) {
        this.hub = hub;
        this.authorizer = authorizer;
        this.idleTimeout = idleTimeout;
        this.allowedOrigins = Set.copyOf(allowedOrigins);
        this.ticketResolver = ticketResolver;
    }

    /**
     * Overrides how often an open socket re-runs the handshake gate — the window in which a session that expired, was
     * logged out or was revoked wholesale can still broadcast this user's uncommitted edits. A revoked <em>role</em>
     * does not wait for this; the hub drops it at once. {@code ZERO} re-checks on every client frame.
     */
    public SpeculationWebSocketServlet withReauthorizationInterval(Duration interval) {
        this.reauthorizeEvery = Objects.requireNonNull(interval, "interval");
        return this;
    }

    @Override
    protected void configure(JettyWebSocketServletFactory factory) {
        factory.setIdleTimeout(idleTimeout);
        factory.setMaxTextMessageSize(CONTAINER_MAX_FRAME_CHARS);
        factory.setCreator((request, response) -> {
            String projectId = ChannelUpgradeGate.projectIdFrom(request.getRequestPath(), PATH_PREFIX);
            if (projectId == null) {
                return null; // not a /speculation/{id} path
            }
            if (!ChannelUpgradeGate.originAllowed(request.getHeader("Origin"), request.getHeader("Host"),
                    allowedOrigins)) {
                response.sendForbidden("origin not allowed for speculation"); // 403 — cross-site upgrade refused
                return null;
            }
            String sessionId = request.getHeader(SESSION_HEADER);
            if (sessionId == null || sessionId.isEmpty()) {
                List<String> ticket = request.getServletParameters().get("ticket");
                sessionId = ticketResolver.resolve(ticket == null || ticket.isEmpty() ? null : ticket.get(0), projectId)
                        .orElse(null);
            }
            PresenceAuthorizer.Decision decision;
            try {
                decision = authorizer.authorize(sessionId, projectId);
            } catch (RuntimeException error) {
                decision = PresenceAuthorizer.Decision.unauthenticated(); // an auth error is a re-authable 401
            }
            switch (decision.outcome()) {
                case AUTHORIZED:
                    String live = sessionId;
                    return new SpeculationEndpoint(hub, projectId, decision.username(),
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
                    response.sendError(401, "speculation requires a valid session"); // client re-auths + retries
                    return null;
                case DENIED:
                default:
                    response.sendForbidden("speculation requires READ on " + projectId); // 403 — must not retry
                    return null;
            }
        });
    }
}
