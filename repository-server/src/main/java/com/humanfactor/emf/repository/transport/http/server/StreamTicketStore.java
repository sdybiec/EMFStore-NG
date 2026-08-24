package com.humanfactor.emf.repository.transport.http.server;

import com.humanfactor.emf.repository.security.SessionId;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Short-lived, single-use tickets that let a browser authenticate the streaming channels — SSE version-events and the
 * presence WebSocket — which cannot send the {@code X-Session-Id} header ({@code EventSource}/{@code WebSocket} take no
 * request headers (ADR 0015 phase 0.2). An authenticated client mints a ticket ({@code POST /stream-tickets}) and then
 * opens {@code EventSource}/{@code WebSocket} with {@code ?ticket=…}; the server redeems it <b>once</b>, exchanging it
 * for the caller's {@link SessionId}. This keeps the durable session id out of URLs (access logs, history, referrer)
 * and needs no cookies (so CORS stays credential-free).
 *
 * <p>A ticket may be bound to a {@code projectId} for defence in depth; redemption for a different project is refused.
 * Authorization is unchanged regardless — the stream handler still READ-authorizes the resolved session — so a ticket
 * only grants <em>session acquisition</em>, never access. Redemption is atomic and single-use: any attempt consumes the
 * token, so a leaked ticket cannot be replayed. Backed by an in-memory map; entries self-expire and are removed on the
 * first redemption attempt (a background sweep is unnecessary at ticket volumes, but expired entries are also skipped
 * lazily on redeem).
 */
public final class StreamTicketStore {

    private static final int TOKEN_BYTES = 32; // 256-bit opaque token

    private record Ticket(SessionId session, String projectId, long expiresAtMillis) {}

    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final long ttlMillis;

    /** A store with the default 60-second ticket lifetime and the system clock. */
    public StreamTicketStore() {
        this(Duration.ofSeconds(60), Clock.systemUTC());
    }

    /** A store with an explicit {@code ttl} and {@code clock} (the clock is injectable so tests can advance time). */
    public StreamTicketStore(Duration ttl, Clock clock) {
        this.ttlMillis = ttl.toMillis();
        this.clock = clock;
    }

    /**
     * Mints a single-use ticket for {@code session}, optionally bound to {@code projectId} ({@code null} ⇒ usable for
     * any project the session can READ). Returns the opaque token to hand to the client.
     */
    public String mint(SessionId session, String projectId) {
        byte[] raw = new byte[TOKEN_BYTES];
        random.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        tickets.put(token, new Ticket(session, projectId, clock.millis() + ttlMillis));
        return token;
    }

    /**
     * Redeems {@code token} for the bound session — <b>once</b>. Returns empty when the token is unknown, already
     * redeemed, expired, or bound to a project other than {@code projectId}. Every call consumes the token, so an
     * expired-or-mismatched ticket cannot be retried.
     */
    public Optional<SessionId> redeem(String token, String projectId) {
        if (token == null || token.isEmpty()) {
            return Optional.empty();
        }
        Ticket t = tickets.remove(token); // single-use: consume on any redemption attempt
        if (t == null || clock.millis() > t.expiresAtMillis()) {
            return Optional.empty();
        }
        if (t.projectId() != null && !t.projectId().equals(projectId)) {
            return Optional.empty();
        }
        return Optional.of(t.session());
    }

    /** The ticket lifetime in seconds — echoed to the client so it can refresh before expiry. */
    public long ttlSeconds() {
        return ttlMillis / 1000;
    }
}
