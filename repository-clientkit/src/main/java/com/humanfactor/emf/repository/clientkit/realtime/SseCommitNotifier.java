package com.humanfactor.emf.repository.clientkit.realtime;

import com.humanfactor.emf.repository.event.VersionEvent;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Production {@link RemoteCommitNotifier} for a <b>remote</b> HTTP server: subscribes to the server's version-event
 * SSE stream ({@code GET /projects/&#123;id&#125;/events}) so the workbench gets real-time commit notifications
 * without polling. Feeds {@link AutoUpdater} exactly like the in-process
 * {@link NotificationTransportCommitNotifier} — the difference is only where the {@code VersionEvent}s come from.
 */
public final class SseCommitNotifier implements RemoteCommitNotifier {

    private final RepositoryHttpClient client;

    public SseCommitNotifier(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public AutoCloseable watch(String projectId, Consumer<VersionEvent> onCommit) {
        return client.subscribeVersionEvents(projectId, onCommit);
    }
}
