package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.editsession.EditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.EditSessionSpace;
import com.humanfactor.emf.repository.editsession.SessionEditor;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The client-core SDK's implementation of the server's {@link EditSessionSdkFactory} seam (ADR 0001, extraction
 * #3). It is the one place that knows how to build a hosted session's SDK instance — a {@link ProjectSpace} with
 * an {@link ApiChangeRecorder} installed — so the {@code EditSessionHost} in {@code repository-server} can open
 * sessions through the neutral factory interface without ever referencing this client type. The composition root
 * hands one of these to the host.
 */
public final class ClientEditSessionSdkFactory implements EditSessionSdkFactory {

    @Override
    public Sdk open(String projectId, Project project, VersionId baseVersion) {
        ProjectSpace space = new ProjectSpace(projectId, project, baseVersion);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Sdk() {
            @Override
            public EditSessionSpace space() {
                return space;
            }

            @Override
            public SessionEditor editor() {
                return recorder;
            }

            @Override
            public void dispose() {
                recorder.uninstall();
            }
        };
    }
}
