package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import java.util.Optional;

/**
 * A row in the Model Repositories view (drill-down {@code vellum-rcp-share-checkout.md} §7): a server-side
 * {@link RemoteProject} together with the local {@link ProjectSpaceView} that checked it out, if any. Lets the view
 * decorate already-checked-out projects and enable/disable actions accordingly.
 *
 * @param remote    the project as it exists on the server
 * @param localNode the local checked-out node, or {@code null} if the project is not in this workspace
 */
public record RemoteProjectEntry(RemoteProject remote, ProjectSpaceView localNode) {

    public boolean checkedOutLocally() {
        return localNode != null;
    }

    public Optional<ProjectSpaceView> local() {
        return Optional.ofNullable(localNode);
    }

    public String projectId() {
        return remote.projectId();
    }
}
