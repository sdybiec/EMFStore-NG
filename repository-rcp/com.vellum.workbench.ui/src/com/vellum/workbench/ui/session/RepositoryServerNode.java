package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import java.util.List;

/**
 * The server root of the Model Repositories tree (drill-down {@code vellum-rcp-model-repositories.md}): the
 * connected server, shown once as the top node, with its projects as children. Carries a display label (host and,
 * when distinct, the server's configured name) and the project rows the view-model listed. A leaf-vs-root type so
 * the tree's content/label providers and the command enablement (which keys off {@link RemoteProjectEntry}) stay
 * simple — project actions never light up on the server node itself.
 */
public record RepositoryServerNode(String label, List<RemoteProjectEntry> projects) {
}
