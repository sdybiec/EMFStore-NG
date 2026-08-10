package com.humanfactor.emf.repository.clientkit.history;

import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Objects;

/**
 * Production {@link HistoryGateway} over a logged-in {@link RepositoryHttpClient} (drill-down
 * {@code vellum-rcp-history-browser.md}). Maps each wire {@link VersionSummary} — now carrying the M7 topology
 * ({@code previous}, {@code mergedFrom}) — into a {@link HistoryEntry}. Tags are empty until the server grows a
 * tag store.
 */
public final class HttpHistoryGateway implements HistoryGateway {

    private final RepositoryHttpClient client;

    public HttpHistoryGateway(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public List<HistoryEntry> history(String projectId, String branch) {
        return client.history(projectId, branch).stream().map(HttpHistoryGateway::toEntry).toList();
    }

    @Override
    public List<String> branches(String projectId) {
        return client.branches(projectId);
    }

    @Override
    public VersionId headOf(String projectId, String branch) {
        return client.headOf(projectId, branch);
    }

    @Override
    public List<AbstractOperation> changesBetween(String projectId, VersionId from, VersionId to) {
        return client.getChanges(projectId, from, to);
    }

    private static HistoryEntry toEntry(VersionSummary v) {
        return new HistoryEntry(v.id(), v.branch(), v.author(), v.message(),
                v.operations(), v.hasSnapshot(), v.previous(), v.mergedFrom(), List.of());
    }
}
