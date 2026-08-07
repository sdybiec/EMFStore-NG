package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.Workspace;
import java.nio.file.Path;

/**
 * The import trust boundary (spec §9.6): neutral decode -> seal verify -> format gate ->
 * CommitValidator-style structural validation -> reconstitute. Never trusts the payload.
 */
public final class WorkspaceImporter {

    public Workspace importInto(Path bundle, Path root, byte[] expectedDigest) {
        throw new UnsupportedOperationException("stub: WorkspaceImporter.importInto — spec §9.6");
    }
}
