package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * Result of a checkout: a materialized {@link Project} at a given version/branch (spec §6.3). Part of the
 * client↔server service surface — the value a client gets back from a checkout over any transport — so it lives
 * beside {@link RepositoryEndpoint} rather than nested in the server-side {@code RepositoryService}.
 */
public record CheckoutResult(Project project, VersionId version, String branch) {
}
