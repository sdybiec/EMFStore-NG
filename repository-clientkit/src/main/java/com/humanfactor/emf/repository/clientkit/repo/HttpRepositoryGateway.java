package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Production {@link RepositoryGateway} over a logged-in {@link RepositoryHttpClient} (drill-down
 * {@code vellum-rcp-share-checkout.md} §3). Backs the Model Repositories view with the M4 server extensions:
 * {@code listProjects}, {@code deleteProject}, and the existing {@code branches}. The wrapped client already
 * carries its session, so the {@link SessionId} argument (from the {@code ServerSession}) is accepted for
 * interface symmetry but the client's own session is what authorizes each call.
 */
public final class HttpRepositoryGateway implements RepositoryGateway {

    private final RepositoryHttpClient client;

    public HttpRepositoryGateway(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public List<RemoteProject> listProjects(SessionId session) {
        return client.listProjects().stream()
                .map(id -> new RemoteProject(id, client.headOf(id, Branch.DEFAULT)))
                .toList();
    }

    @Override
    public List<String> branches(SessionId session, String projectId) {
        return client.branches(projectId);
    }

    /**
     * Enriches the default (head + branches) with the head version's author/message from the trunk history and
     * the project ACL. Both are best-effort: an empty or unreadable history leaves the author/message blank, and
     * a caller without permission to read the ACL gets no grants — the dialog shows what it can either way.
     */
    @Override
    public RemoteProjectDetails details(SessionId session, String projectId) {
        VersionId head = client.headOf(projectId, Branch.DEFAULT);
        String author = "";
        String message = "";
        try {
            for (VersionSummary version : client.history(projectId, Branch.DEFAULT)) {
                if (version.id().equals(head)) {
                    author = version.author();
                    message = version.message();
                    break;
                }
            }
        } catch (RuntimeException historyUnavailable) {
            // leave author/message blank — the head id and branches are still worth showing
        }
        Map<String, Role> grants;
        try {
            grants = client.listGrants(projectId);
        } catch (RuntimeException notPermitted) {
            grants = Map.of(); // a non-administrator may not read the ACL; role simply shows as unknown
        }
        String metamodelId = null;
        try {
            metamodelId = client.metamodelOf(projectId); // ADR 0008; null for a legacy project or an older server
        } catch (RuntimeException unavailable) {
            // best-effort — leave the metamodel id unknown, exactly as for a legacy project
        }
        String contentType = null;
        try {
            contentType = client.contentTypeOf(projectId); // ADR 0014; null when not recorded or an older server
        } catch (RuntimeException unavailable) {
            // best-effort — leave the content-type unknown
        }
        return new RemoteProjectDetails(projectId, head, author, message, client.branches(projectId), grants,
                metamodelId, contentType);
    }

    /** Reads the ACL directly (lighter than {@link #details}); a caller who cannot read it gets {@code null}. */
    @Override
    public Role roleOf(SessionId session, String projectId, String principal) {
        try {
            return client.listGrants(projectId).get(principal);
        } catch (RuntimeException notPermitted) {
            return null; // the ACL is not readable by this caller → role unknown, treated as read-only
        }
    }

    @Override
    public void deleteProject(SessionId session, String projectId, String confirmation) {
        client.deleteProject(projectId, confirmation);
    }

    @Override
    public byte[] exportHistory(SessionId session, String projectId) {
        return client.exportHistory(projectId);
    }

    @Override
    public void importHistory(SessionId session, String projectId, byte[] bundle) {
        client.importHistory(projectId, bundle);
    }

    @Override
    public void uploadMetamodel(SessionId session, String projectId, byte[] ecore) {
        client.uploadMetamodel(projectId, ecore);
    }

    @Override
    public byte[] downloadMetamodel(SessionId session, String projectId) {
        return client.downloadMetamodel(projectId);
    }

    @Override
    public String publishMetamodel(SessionId session, String nsUri, byte[] ecore) {
        return client.putCatalogMetamodel(nsUri, ecore);
    }

    @Override
    public byte[] fetchCatalogMetamodel(SessionId session, String nsUri) {
        return client.catalogMetamodel(nsUri);
    }
}
