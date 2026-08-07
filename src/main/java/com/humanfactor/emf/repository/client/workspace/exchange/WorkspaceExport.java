package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.protocol.FormatVersion;
import java.util.List;

/**
 * A sealed, portable workspace bundle — mirrors MergeAuditExport (spec §9.1):
 * deterministic {@code canonical} form + {@code digest} seal.
 */
public record WorkspaceExport(FormatVersion formatVersion, List<ServerInfo> servers,
                              List<ProjectEntry> projects, List<BlobRef> blobs,
                              byte[] canonical, byte[] digest) {

    /** Detect any alteration against a digest held out-of-band (spec §9.3). */
    public boolean verify(byte[] expectedDigest) {
        throw new UnsupportedOperationException("stub: WorkspaceExport.verify — spec §9.3");
    }

    /** Internal self-consistency of the seal (spec §9.3). */
    public boolean isIntact() {
        throw new UnsupportedOperationException("stub: WorkspaceExport.isIntact — spec §9.3");
    }
}
