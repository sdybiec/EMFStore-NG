package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.version.VersionId;

/**
 * Durable descriptor of a checked-out project space (spec §4.1).
 * Materialized on demand into a live {@code ProjectSpace} (spec §5.3).
 *
 * <p>{@code stateKey} is the <b>opaque</b> handle to this project's slot in the managed {@link WorkspaceStore} — the
 * store alone interprets it. {@link FilesystemWorkspaceStore} makes it an absolute directory path; a browser store
 * (IndexedDB/OPFS) makes it a database key. It is a {@code String} (not a {@code java.nio.file.Path}) so the client
 * tier transpiles to the browser with no filesystem type on the seam (ADR 0015 phase 2).
 */
public record ProjectSpaceHandle(String projectId, String localName, ServerRef origin,
                                 VersionId baseVersion, String stateKey) {}
