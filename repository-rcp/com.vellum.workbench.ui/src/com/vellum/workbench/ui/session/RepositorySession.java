package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.history.HistoryGateway;
import com.humanfactor.emf.repository.client.health.ClientHealth;
import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.clientkit.repo.ServerSession;
import com.humanfactor.emf.repository.clientkit.session.ClientSession;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

/**
 * The connected repository session the M4/M7 views read (drill-down {@code vellum-rcp-model-repositories.md},
 * {@code vellum-rcp-history-browser.md}): a logged-in {@link ServerSession}, the gateways over the same transport,
 * and the {@link RepositoryHttpClient} itself so per-project sync/blob gateways (M5/M6/M9) can be built on demand —
 * a {@code ControllerSyncGateway} needs the client, exactly as {@code VellumCli} builds one at checkout. The Connect
 * flow builds it and publishes it via {@link WorkbenchSession#setRepositorySession}; the views observe it and
 * populate. Read-only view parts stay on the kit's gateway seams; only the sync/blob machinery reaches for
 * {@link #client()}.
 *
 * <p>It also carries the offline-first runtime state for this connection (ADR&nbsp;0006, Phase&nbsp;1): the
 * {@link ClientSession} state machine (login / transparent re-auth / expiry — driven by the transport's
 * re-authentication hook) and the {@link ConnectivityMonitor} (ONLINE / OFFLINE / CHECKING — fed by the outcomes of
 * server calls). The status bar and command enablement read these instead of inferring connection health from a raw
 * {@code null} check.
 *
 * @param connection   the logged-in server connection (carries the session token the gateways authenticate with)
 * @param client       the logged-in transport client, for building per-project sync/blob gateways
 * @param repositories the M4 repository gateway (list/branches/delete)
 * @param history      the M7 history gateway (version graph, tags, compare)
 * @param clientSession the client-side session state machine for this connection
 * @param connectivity the reachability monitor for this connection
 * @param health       this connection's client counters and state, which the monitor follows for reachability —
 *                     and the handle a diagnostics view reads for the counters and the incident recorder
 */
public record RepositorySession(ServerSession connection, RepositoryHttpClient client,
                                RepositoryGateway repositories, HistoryGateway history,
                                ClientSession clientSession, ConnectivityMonitor connectivity,
                                ClientHealth health) {
}
