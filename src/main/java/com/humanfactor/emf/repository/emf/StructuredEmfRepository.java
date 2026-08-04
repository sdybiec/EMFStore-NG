package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;

/**
 * Wires <b>resource-per-model</b> EMF workspaces into the repository's share/checkout (spec §6.1, §14.4;
 * design note {@code docs/design/reserved-structure-metamodel.md}). A client holds a structured workspace —
 * a {@code structure} resource plus one resource per model — and this bridge maps it through
 * {@link ResourcePerModelMapper} to the single unified {@link Project} the server versions, so history stays
 * per-project while the client's on-disk view stays split per model.
 *
 * <ul>
 *   <li><b>share</b> — read the workspace (entry point: its structure resource) into one {@code Project} and
 *       share it, so the whole multi-model project becomes one versioned history;</li>
 *   <li><b>checkout</b> — resolve the head into one {@code Project} and materialize it back into a fresh
 *       workspace of split resources, each model at its folder-path URI.</li>
 * </ul>
 *
 * <p>Because storage is per-project, renaming or moving a model between checkouts changes which file its
 * domain content lands in on the next checkout — the folder tree drives the layout.
 */
public final class StructuredEmfRepository {

    private final ResourcePerModelMapper perModel = new ResourcePerModelMapper();

    /** The version checked out plus the physical layout it was written into. */
    public record Checkout(VersionId version, String branch, ProjectLayout layout) {
    }

    /**
     * Shares the structured workspace in {@code workspace} (whose entry point is {@code structureUri}) as one
     * versioned project, returning the initial {@link Version}.
     */
    public Version share(RepositoryService service, String projectId, ResourceSet workspace,
                         URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return service.share(projectId, unified, log);
    }

    /**
     * Checks out {@code projectId}'s head into {@code into} as split resources under {@code baseUri}, returning
     * the version and the layout produced.
     */
    public Checkout checkout(RepositoryService service, String projectId, ResourceSet into,
                             EPackage structurePkg, URI baseUri) {
        CheckoutResult result = service.checkout(projectId);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }

    // ---- secured overloads -----------------------------------------------------

    /**
     * Shares the structured workspace through a {@link SecuredRepositoryService} under session {@code sid}
     * (spec §10): the same flow, gated by authentication and the per-project ACL (the sharer becomes the
     * project's owner).
     */
    public Version share(SecuredRepositoryService service, SessionId sid, String projectId,
                         ResourceSet workspace, URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return service.share(sid, projectId, unified, log);
    }

    /**
     * Checks out through a {@link SecuredRepositoryService} under session {@code sid} (spec §10): a caller
     * without READ on the project is refused before any resource is written.
     */
    public Checkout checkout(SecuredRepositoryService service, SessionId sid, String projectId,
                             ResourceSet into, EPackage structurePkg, URI baseUri) {
        CheckoutResult result = service.checkout(sid, projectId);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }

    // ---- remote overloads ------------------------------------------------------

    /**
     * Shares the structured workspace over the network through an already-logged-in {@link RepositoryHttpClient}
     * (spec §6, §14.8): the identical flow — read the workspace into one {@link Project} and share it — runs
     * unchanged over the JSON/HTTPS wire, the client carrying its session on every request.
     */
    public VersionId share(RepositoryHttpClient client, String projectId, ResourceSet workspace,
                           URI structureUri, LogMessage log) {
        Project unified = perModel.read(workspace, structureUri);
        return client.share(projectId, unified, log);
    }

    /** Checks out {@code projectId}'s head over the network into {@code into} as split resources. */
    public Checkout checkout(RepositoryHttpClient client, String projectId, ResourceSet into,
                             EPackage structurePkg, URI baseUri) {
        CheckoutResult result = client.checkout(projectId, Branch.DEFAULT);
        ProjectLayout layout = perModel.write(result.project(), into, structurePkg, baseUri);
        return new Checkout(result.version(), result.branch(), layout);
    }
}
