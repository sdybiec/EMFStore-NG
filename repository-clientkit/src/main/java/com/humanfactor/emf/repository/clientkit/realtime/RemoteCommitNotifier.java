package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.event.VersionEvent;
import java.util.function.Consumer;

/**
 * Delivers remote-commit notifications for a project (the platform's {@code VersionEvent}s). The seam that keeps
 * {@link AutoUpdater} headless-testable and independent of how notifications arrive: the production binding
 * ({@link NotificationTransportCommitNotifier}) wraps the SDK {@code NotificationTransport} for a co-located
 * server, while a remote server can be watched by a polling source over {@code headOf}.
 */
@FunctionalInterface
public interface RemoteCommitNotifier {

    /**
     * Watch {@code projectId} for remote commits, delivering each {@code VersionEvent} to {@code onCommit}.
     * Closing the returned handle stops delivery.
     */
    AutoCloseable watch(String projectId, Consumer<VersionEvent> onCommit);
}
