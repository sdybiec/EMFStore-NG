package com.vellum.workbench.ui.session;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import java.util.List;

/**
 * A server root of the Model Repositories tree (drill-down {@code vellum-rcp-model-repositories.md}): one server, shown
 * as a top node with its projects as children. Carries its {@link SavedServer} definition (so it stays listed after
 * Disconnect and can be re-connected — P3 saved-servers registry), the {@link RepositorySession} it is connected
 * through when connected ({@code null} when the saved server is disconnected — so per-node Connect/Disconnect/Remove
 * act on <em>this</em> server, P2/P3 multi-server), a display label, and the project rows the view-model listed (empty
 * when disconnected). A leaf-vs-root type so the tree's content/label providers and the command enablement (which keys
 * off {@link RemoteProjectEntry}) stay simple — project actions never light up on the server node itself.
 */
public record RepositoryServerNode(SavedServer saved, RepositorySession session, String label,
                                   List<RemoteProjectEntry> projects) {

    /** Whether this server currently has a live session (a connected root) versus a saved-but-disconnected root. */
    public boolean connected() {
        return session != null;
    }
}
