package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.version.VersionId;

/** One project's payload inside a bundle: materialized state + pending ops (spec §9.1). */
public record ProjectEntry(String projectId, String localName, String originServerId,
                           VersionId baseVersion, CommitToken commitToken,
                           byte[] state, byte[] pending, byte[] mergeAudit) {}
