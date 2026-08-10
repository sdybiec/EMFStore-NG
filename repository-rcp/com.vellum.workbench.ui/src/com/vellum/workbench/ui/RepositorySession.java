package com.vellum.workbench.ui;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerConnection;

/**
 * The connected repository session the M4/M7 views read (drill-down {@code vellum-rcp-model-repositories.md},
 * {@code vellum-rcp-history-browser.md}): a logged-in {@link ServerConnection} and the gateways over the same
 * transport. The Connect flow builds it (a {@code RepositoryHttpClient} → {@code HttpRepositoryGateway} /
 * {@code HttpHistoryGateway}) and publishes it via {@link WorkbenchSession#setRepositorySession}; the views observe
 * it and populate. Kept a plain holder so the views never touch the transport directly — they see only the kit's
 * seams.
 *
 * @param connection   the logged-in server connection (carries the session token the gateways authenticate with)
 * @param repositories the M4 repository gateway (list/branches/delete)
 * @param history      the M7 history gateway (version graph, tags, compare)
 */
public record RepositorySession(ServerConnection connection, RepositoryGateway repositories, HistoryGateway history) {
}
