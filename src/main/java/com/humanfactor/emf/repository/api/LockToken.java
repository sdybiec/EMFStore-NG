package com.humanfactor.emf.repository.api;

/**
 * An opaque, ownable {@code sync}-lock lease (spec §7.3). Part of the client↔server contract:
 * {@link RepositoryEndpoint#acquireLock} returns it and {@link RepositoryEndpoint#releaseLock} consumes it, so
 * it lives beside the endpoint rather than inside the server-side {@code LockManager} that mints it.
 */
public record LockToken(String projectId, String owner, long expiresAt, long id) {
}
