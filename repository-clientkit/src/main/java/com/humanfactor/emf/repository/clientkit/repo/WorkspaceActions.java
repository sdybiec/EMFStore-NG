package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.UserSession;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypes;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelDistribution;
import com.humanfactor.emf.repository.clientkit.mapping.ProjectMetamodel;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;

/**
 * The headless share/checkout workspace primitives (M4; drill-down {@code vellum-rcp-share-checkout.md} §4/§7.3;
 * ADR 0011 phase 2, §4.3). Each is a pure {@code client → workspace → metamodel-distribution} sequence with no SWT,
 * JFace, or Eclipse dependency, so the interactive RCP handlers and any headless embedder drive the exact same SDK
 * flow. Metamodel distribution goes through the neutral {@link MetamodelDistribution} seam and is best-effort
 * throughout — share/checkout succeed regardless of whether a metamodel could be published or fetched.
 *
 * <p>Promoted out of the RCP {@code ShareActions}/{@code Checkouts}: the workbench keeps thin adapters that unpack
 * their view session and (for Share) refresh the Model Repositories view; everything that touches the transport
 * client, the workspace, and the metamodel seam lives here.
 */
public final class WorkspaceActions {

    private WorkspaceActions() {
    }

    /**
     * Shares {@code node} to {@code connection}'s server under {@code projectId} with {@code message} (a default is
     * used when it is blank): mints v0 via {@code client.share} (making the sharer project ADMIN), publishes the
     * project's metamodel best-effort, then records the {@code SHARED} transition in {@code workspace}. Returns the
     * minted root version. Runs on the caller's thread; wrap in a progress runnable for large projects. Does no UI
     * refresh — the caller re-lists any affected view.
     */
    public static VersionId shareLocal(RepositoryHttpClient client, ServerSession connection, WorkspaceView workspace,
                                       ProjectSpaceView node, String projectId, String message) {
        Project project = node.open().project();
        String author = connection.session().map(UserSession::username).orElse("");
        LogMessage log = new LogMessage(author, Instant.now(),
                message == null || message.isBlank() ? "share " + projectId : message);
        // ADR 0008: persist the project's metamodel id at share time, so Open Version / Open Model resolve it later
        // with no prompt. Derived from the models' recorded metamodel; null (no id recorded) when it can't be determined.
        String metamodelId = ProjectMetamodel.idOf(project);
        // ADR 0014: also record the metamodel-neutral content-type (the generalization of the metamodel id) so a
        // checkout can decide, before materializing, whether it can already interpret the project. Null (heterogeneous
        // or unrecorded) mirrors the metamodel-id behaviour; an older server simply ignores the extra field.
        String contentType = ProjectMetamodel.contentTypeOf(project);
        VersionId root = client.share(projectId, project, log, metamodelId, contentType);
        publishMetamodel(client, projectId, metamodelId, contentType);
        ServerRef origin = connection.server().ref();
        workspace.share(projectId, projectId, project, root, origin);
        return root;
    }

    /**
     * Ensures the caller can interpret the checked-out project's schema. <b>Content-type-first</b> (ADR 0014): dispatch
     * to the {@link ContentTypeHandler} for the project's recorded content-type — if it is already resolvable, nothing
     * is fetched; otherwise the backing artifact (the {@code .ecore} the server holds, keyed by the handler's
     * distribution key) is downloaded and registered through the handler. Falls back to the metamodel-id path (ADR
     * 0008, Option B(i)) when the project records no content-type (a legacy project or an older server) or no handler is
     * bound (headless / no EMF layer). Best-effort throughout — checkout lands regardless. UI-free, so it is callable
     * off the UI thread.
     */
    public static void ensureMetamodel(RepositoryHttpClient client, String projectId) {
        try {
            String recorded = client.contentTypeOf(projectId);
            if (recorded != null && !recorded.isBlank()) {
                ContentType contentType = ContentType.parse(recorded);
                java.util.Optional<ContentTypeHandler> handler = ContentTypes.handlerFor(contentType);
                if (handler.isPresent()) {
                    ContentTypeHandler h = handler.get();
                    if (!h.isResolvable(contentType)) {
                        byte[] artifact = fetchMetamodel(client, projectId, h.distributionKey(contentType));
                        if (artifact != null) {
                            h.register(contentType, artifact);
                        }
                    }
                    return; // handled through the neutral content-type seam
                }
            }
        } catch (RuntimeException neutralUnavailable) {
            // best-effort — fall through to the legacy metamodel-id path (older server, or a malformed content-type)
        }

        // Legacy fallback (ADR 0008): resolve by the recorded metamodel id through the MetamodelDistribution seam.
        MetamodelDistribution.access().ifPresent(access -> {
            try {
                String nsUri = client.metamodelOf(projectId);
                if (nsUri == null || nsUri.isBlank() || access.isRegistered(nsUri)) {
                    return;
                }
                byte[] ecore = fetchMetamodel(client, projectId, nsUri);
                if (ecore != null) {
                    access.register(ecore);
                }
            } catch (RuntimeException fetchFailed) {
                // best-effort — the checkout still lands; the metamodel can be registered manually if needed
            }
        });
    }

    /**
     * Whether any workspace project was checked out from the server at {@code host} — the Remove-Server guard (P3).
     * Origin is tracked per {@link ServerRef} (host-scoped), so this is conservative for two servers sharing a host:
     * it reports {@code true} while any checkout from that host exists.
     */
    public static boolean checkedOutFrom(WorkspaceView workspace, String host) {
        if (workspace == null || host == null) {
            return false;
        }
        for (ProjectSpaceView node : workspace.projects()) {
            ServerRef origin = node.handle().origin();
            if (origin != null && host.equals(origin.serverId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Makes the project's metamodel available on the server so a client that lacks it can fetch and register it on
     * checkout. <b>Prefers the server-wide catalog</b> (Option B(ii)) — content-addressed, so identical metamodels are
     * stored once across projects — and falls back to a <b>per-project attachment</b> (Option B(i)) when the server has
     * no catalog. Best-effort throughout: the project is shared regardless (older server, no EMF layer, or refusal).
     */
    private static void publishMetamodel(RepositoryHttpClient client, String projectId, String metamodelId,
                                         String contentType) {
        // Content-type-first (ADR 0014): let the family handler produce the backing artifact, published under its own
        // distribution key (EMF: the nsURI, so the catalog dedups by metamodel identity). A family with no downloadable
        // schema (handler.backingArtifact empty) publishes nothing — the modelled EMF-free case.
        try {
            if (contentType != null && !contentType.isBlank()) {
                ContentType ct = ContentType.parse(contentType);
                java.util.Optional<ContentTypeHandler> handler = ContentTypes.handlerFor(ct);
                if (handler.isPresent()) {
                    handler.get().backingArtifact(ct)
                            .ifPresent(artifact -> putBackingArtifact(client, projectId, handler.get().distributionKey(ct), artifact));
                    return; // handled through the neutral content-type seam
                }
            }
        } catch (RuntimeException neutralUnavailable) {
            // best-effort — fall through to the legacy metamodel-id path
        }

        // Legacy fallback (ADR 0008): publish the .ecore by nsURI through the MetamodelDistribution seam.
        if (metamodelId == null || metamodelId.isBlank()) {
            return;
        }
        MetamodelDistribution.access().ifPresent(access -> {
            byte[] ecore = access.metamodelFor(metamodelId);
            if (ecore != null) {
                putBackingArtifact(client, projectId, metamodelId, ecore);
            }
        });
    }

    /** Publishes {@code artifact} under {@code distributionKey}: server-wide catalog (B(ii)) first, per-project (B(i)) fallback. */
    private static void putBackingArtifact(RepositoryHttpClient client, String projectId, String distributionKey,
                                           byte[] artifact) {
        try {
            client.putCatalogMetamodel(distributionKey, artifact); // B(ii): de-duplicated across projects
        } catch (RuntimeException noCatalog) {
            try {
                client.uploadMetamodel(projectId, artifact); // B(i): per-project fallback
            } catch (RuntimeException attachFailed) {
                // best-effort — the project is shared regardless
            }
        }
    }

    /**
     * The project's metamodel bytes, <b>preferring the server-wide catalog</b> (Option B(ii), fetched by nsURI) and
     * falling back to the <b>per-project attachment</b> (Option B(i)) when the catalog has no entry or the server has
     * no catalog. Returns {@code null} when neither has it.
     */
    private static byte[] fetchMetamodel(RepositoryHttpClient client, String projectId, String nsUri) {
        try {
            byte[] fromCatalog = client.catalogMetamodel(nsUri);
            if (fromCatalog != null) {
                return fromCatalog;
            }
        } catch (RuntimeException noCatalog) {
            // fall through to the per-project attachment
        }
        return client.downloadMetamodel(projectId);
    }
}
