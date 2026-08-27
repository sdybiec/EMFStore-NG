package com.humanfactor.emf.repository.event;

import java.util.function.Consumer;

/**
 * Server→client update notifications (spec §14.5). Notifications are best-effort hints —
 * clients still pull via {@code update}, which remains authoritative. The production
 * binding is WebSocket/SSE via the gateway.
 */
public interface NotificationTransport {

    /** Subscribes a listener to a project's version events (authorized like a read). */
    void subscribe(String projectId, Consumer<VersionEvent> listener);

    /**
     * Publishes an event to subscribers (best-effort).
     *
     * <p><b>Must not block the caller, and must not run subscribers on the caller's thread.</b> The server
     * publishes from inside the per-project commit critical section, so anything an implementation does here is
     * charged to commit latency on that project — the one dimension Vellum cannot scale. An implementation hands
     * the event to its own dispatch and returns; {@link InMemoryNotificationTransport} does that with a bounded,
     * discard-oldest queue on a single daemon thread.
     *
     * <p>Dropping is permitted, and is why the bound is safe: an event is a pointer, so a lost one is staleness
     * the client's next pull repairs rather than a wrong answer.
     */
    void publish(VersionEvent event);
}
