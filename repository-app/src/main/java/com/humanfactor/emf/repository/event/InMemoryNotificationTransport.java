package com.humanfactor.emf.repository.event;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * In-process {@link NotificationTransport} (best-effort, at-most-once). A subscriber
 * whose listener throws does not affect other subscribers.
 */
public final class InMemoryNotificationTransport implements NotificationTransport {

    private final Map<String, List<Consumer<VersionEvent>>> listeners = new ConcurrentHashMap<>();

    @Override
    public void subscribe(String projectId, Consumer<VersionEvent> listener) {
        listeners.computeIfAbsent(projectId, k -> new CopyOnWriteArrayList<>()).add(listener);
    }

    @Override
    public void publish(VersionEvent event) {
        List<Consumer<VersionEvent>> subscribers = listeners.get(event.projectId());
        if (subscribers == null) {
            return;
        }
        for (Consumer<VersionEvent> listener : subscribers) {
            try {
                listener.accept(event);
            } catch (RuntimeException ignored) {
                // best-effort: a failing subscriber must not break delivery to others
            }
        }
    }
}
