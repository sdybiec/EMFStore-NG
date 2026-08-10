package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.event.NotificationTransport;
import com.humanfactor.emf.repository.event.VersionEvent;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Production {@link RemoteCommitNotifier} over the SDK {@link NotificationTransport} — the version-event bus a
 * co-located server (e.g. the bundled Local Vellum, in-process) publishes to on every commit. Since the transport
 * has no unsubscribe, {@link #watch} returns a handle whose {@code close()} soft-unsubscribes: the wrapped
 * consumer stops delivering once closed.
 */
public final class NotificationTransportCommitNotifier implements RemoteCommitNotifier {

    private final NotificationTransport transport;

    public NotificationTransportCommitNotifier(NotificationTransport transport) {
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    @Override
    public AutoCloseable watch(String projectId, Consumer<VersionEvent> onCommit) {
        AtomicBoolean active = new AtomicBoolean(true);
        transport.subscribe(projectId, event -> {
            if (active.get()) {
                onCommit.accept(event);
            }
        });
        return () -> active.set(false);
    }
}
