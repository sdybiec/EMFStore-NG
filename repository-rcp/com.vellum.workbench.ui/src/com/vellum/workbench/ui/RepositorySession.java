package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerConnection;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

/**
 * The connected repository session the M4/M7 views read (drill-down {@code vellum-rcp-model-repositories.md},
 * {@code vellum-rcp-history-browser.md}): a logged-in {@link ServerConnection}, the gateways over the same transport,
 * and the {@link RepositoryHttpClient} itself so per-project sync/blob gateways (M5/M6/M9) can be built on demand —
 * a {@code ControllerSyncGateway} needs the client, exactly as {@code VellumCli} builds one at checkout. The Connect
 * flow builds it and publishes it via {@link WorkbenchSession#setRepositorySession}; the views observe it and
 * populate. Read-only view parts stay on the kit's gateway seams; only the sync/blob machinery reaches for
 * {@link #client()}.
 *
 * @param connection   the logged-in server connection (carries the session token the gateways authenticate with)
 * @param client       the logged-in transport client, for building per-project sync/blob gateways
 * @param repositories the M4 repository gateway (list/branches/delete)
 * @param history      the M7 history gateway (version graph, tags, compare)
 */
public record RepositorySession(ServerConnection connection, RepositoryHttpClient client,
                                RepositoryGateway repositories, HistoryGateway history) {
}
