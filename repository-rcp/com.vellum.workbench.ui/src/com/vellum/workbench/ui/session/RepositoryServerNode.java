package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import java.util.List;

/**
 * A server root of the Model Repositories tree (drill-down {@code vellum-rcp-model-repositories.md}): one connected
 * server, shown as a top node with its projects as children. Carries the {@link RepositorySession} it stands for (so
 * per-node connection actions — Disconnect Server — act on <em>this</em> server, P2 multi-server), a display label
 * (host:port and, when distinct, the server's configured name), and the project rows the view-model listed. A
 * leaf-vs-root type so the tree's content/label providers and the command enablement (which keys off
 * {@link RemoteProjectEntry}) stay simple — project actions never light up on the server node itself.
 */
public record RepositoryServerNode(RepositorySession session, String label, List<RemoteProjectEntry> projects) {
}
