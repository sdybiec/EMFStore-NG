package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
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
}
