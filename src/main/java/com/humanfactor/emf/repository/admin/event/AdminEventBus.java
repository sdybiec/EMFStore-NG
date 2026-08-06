package com.humanfactor.emf.repository.admin.event;

import java.util.function.Consumer;

/**
 * A publish/subscribe bus for {@link AdminEvent}s (design note admin-operator-ui, real-time push). The
 * {@link AdminControlApi} publishes on each command; the admin HTTP endpoint subscribes and streams the events
 * to consoles over SSE, which then re-pull authoritative state.
 *
 * <p>This is a <b>per-node, in-process</b> seam ({@link InMemoryAdminEventBus}) — a console streaming from one
 * node sees the actions that flow through that node. A fleet-wide bus (DB-tail, per the realtime-pubsub design
 * note) is the natural follow-on; it drops in behind the same interface without touching publishers or the SSE
 * endpoint.
 */
public interface AdminEventBus {

    /** Publishes an event to all current subscribers (best-effort; a slow subscriber must not block others). */
    void publish(AdminEvent event);

    /** Subscribes a listener; {@link Subscription#close()} unsubscribes it. */
    Subscription subscribe(Consumer<AdminEvent> listener);

    /** A live subscription; closing it detaches the listener. */
    interface Subscription extends AutoCloseable {
        @Override
        void close();
    }
}
