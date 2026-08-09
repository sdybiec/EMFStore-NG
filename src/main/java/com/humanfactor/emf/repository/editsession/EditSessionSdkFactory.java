package com.humanfactor.emf.repository.editsession;

import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * Constructs the client-core SDK instance a hosted session runs on, behind a core-owned interface (ADR 0001,
 * extraction #3). The {@code EditSessionHost} lives in {@code repository-server} and must not {@code new} the
 * client SDK ({@code ProjectSpace} + {@code ApiChangeRecorder}) directly — that would be the {@code server →
 * client} edge the split forbids. Instead the host is handed this factory; the client module provides the one
 * implementation ({@code client.ClientEditSessionSdkFactory}) and the composition root wires it in.
 */
public interface EditSessionSdkFactory {

    /**
     * Opens a fresh SDK instance for a checked-out project: a {@link EditSessionSpace} seeded with
     * {@code project} at {@code baseVersion}, and a {@link SessionEditor} installed into it so recorded edits
     * accumulate as pending operations.
     */
    Sdk open(String projectId, Project project, VersionId baseVersion);

    /** One session's SDK instance — the space it edits, the editor that records into it, and its disposal. */
    interface Sdk {

        EditSessionSpace space();

        SessionEditor editor();

        /** Releases the SDK's resources (uninstalls the recorder); uncommitted edits are discarded. */
        void dispose();
    }
}
