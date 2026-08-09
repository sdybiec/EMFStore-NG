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

    /** Publishes an event to subscribers (best-effort). */
    void publish(VersionEvent event);
}
