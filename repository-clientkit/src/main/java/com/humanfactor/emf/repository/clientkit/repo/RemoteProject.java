package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * A project as it exists on a server (drill-down {@code vellum-rcp-share-checkout.md} §3): its id and the head
 * version of its trunk. Returned by {@link RepositoryGateway#listProjects} — the {@code listProjects} surface the
 * drill-down flags as the one additive server/wire extension M4 needs.
 */
public record RemoteProject(String projectId, VersionId head) {
}
