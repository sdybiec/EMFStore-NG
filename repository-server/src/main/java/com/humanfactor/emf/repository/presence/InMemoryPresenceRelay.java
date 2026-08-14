package com.humanfactor.emf.repository.presence;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * An in-process {@link PresenceRelay} that joins several {@link PresenceHub}s living in one JVM — the headless double
 * the fleet relay stands in for, and the way a multi-node scenario is exercised in a single test. Publish fans the
 * update to every current subscriber (including the publisher's own hub, which filters its own {@code origin}), and a
 * listener that throws is isolated so it cannot break delivery to the others.
 */
public final class InMemoryPresenceRelay implements PresenceRelay {

    private final List<Consumer<PresenceUpdate>> listeners = new CopyOnWriteArrayList<>();

    @Override
    public void publish(PresenceUpdate update) {
        for (Consumer<PresenceUpdate> listener : listeners) {
            try {
                listener.accept(update);
            } catch (RuntimeException ignored) {
                // A misbehaving subscriber must not block delivery to the rest.
            }
        }
    }

    @Override
    public Subscription subscribe(Consumer<PresenceUpdate> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);
    }

    /** Number of live subscribers (for tests / diagnostics). */
    public int subscriberCount() {
        return listeners.size();
    }
}
