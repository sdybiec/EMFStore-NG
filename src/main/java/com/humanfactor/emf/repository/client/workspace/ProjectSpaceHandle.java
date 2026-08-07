package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.version.VersionId;
import java.nio.file.Path;

/**
 * Durable descriptor of a checked-out project space (spec §4.1).
 * Materialized on demand into a live {@code ProjectSpace} (spec §5.3).
 */
public record ProjectSpaceHandle(String projectId, String localName, ServerRef origin,
                                 VersionId baseVersion, Path stateDir) {}
