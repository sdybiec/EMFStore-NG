package com.humanfactor.emf.repository.admin.event;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Per-node, in-process {@link AdminEventBus}. Delivery is best-effort and non-blocking: publish iterates a
 * copy-on-write listener list, and a listener that throws is isolated so it cannot break delivery to the
 * others (an event is only a hint — a dropped one is reconciled by the console's next pull).
 */
public final class InMemoryAdminEventBus implements AdminEventBus {

    private final List<Consumer<AdminEvent>> listeners = new CopyOnWriteArrayList<>();

    @Override
    public void publish(AdminEvent event) {
        for (Consumer<AdminEvent> listener : listeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // A misbehaving subscriber must not block delivery to the rest.
            }
        }
    }

    @Override
    public Subscription subscribe(Consumer<AdminEvent> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Number of live subscribers (for tests / diagnostics). */
    public int subscriberCount() {
        return listeners.size();
    }
}
