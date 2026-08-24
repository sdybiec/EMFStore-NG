package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * The persisted header of a {@link PendingLog}: a recovering {@link ProjectSpace}'s identity, its base version, and the
 * durable idempotency token for the current pending batch (spec §14.2/§14.3). A portable value on the {@link PendingLog}
 * seam, so a browser store returns the same shape the filesystem {@link FilePendingLog} does.
 *
 * @param projectId    the space's project id (never null)
 * @param baseVersion  the committed base version, or {@code null} if never shared/checked out
 * @param commitToken  the in-flight commit token's value, or {@code null} when none is pending
 */
public record PendingLogHeader(String projectId, VersionId baseVersion, String commitToken) {}
