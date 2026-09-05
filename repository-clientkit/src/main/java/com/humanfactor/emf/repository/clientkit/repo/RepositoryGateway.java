package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;

/**
 * The workbench's view of a server's project catalog (drill-down {@code vellum-rcp-share-checkout.md} §3, §7). A
 * seam so the Model Repositories view-model is testable headless; the production binding is backed by
 * {@code RepositoryHttpClient} plus the two <em>additive</em> server APIs the drill-down flags:
 *
 * <ul>
 *   <li>{@link #listProjects} → the new {@code GET /projects} (filtered to what the caller may READ) — <b>gap</b>;</li>
 *   <li>{@link #deleteProject} → the new {@code POST /projects/&#123;id&#125;/delete} (ADMINISTER + typed confirm) — <b>gap</b>;</li>
 *   <li>{@link #branches} → the existing {@code RepositoryHttpClient.branches}.</li>
 * </ul>
 *
 * Share and checkout themselves stay in the EMF/UI layer (they need {@code StructuredEmfRepository} and a
 * {@code ResourceSet}); this gateway covers only the catalog operations the repositories view drives.
 *
 * <h2>What the throwing defaults are for</h2>
 * Six members below default to {@code UnsupportedOperationException}. That is for a <b>third-party or reduced</b>
 * binding — one that compiles against this seam and fails predictably on a capability it does not have. It is not a
 * licence for a binding shipped here: {@code RepositoryGatewayContract} exercises every member, so a kit gateway that
 * inherited one would fail its own conformance run rather than pass it.
 *
 * <p>Worth stating because the opposite was true for a long time and cost exactly what you would expect. The contract
 * covered four of these eleven members, so inheriting the other seven was <em>conformant</em>: the fake in
 * {@code repository-clientkit-testkit} could not do metamodels or history at all, and the Hessian binding inherited
 * the history pair behind a comment saying the port did not serve them — which had stopped being true. A default that
 * throws is a decision about reduced implementations; it should never be reachable by accident in a complete one.
 */
public interface RepositoryGateway {

    /** Projects the session may READ, each with its trunk head (the flagged {@code listProjects} extension). */
    List<RemoteProject> listProjects(SessionId session);

    /** Branch names for a project (existing {@code client.branches}). */
    List<String> branches(SessionId session, String projectId);

    /**
     * The properties of one project (for the view's <em>Project properties</em> dialog) — a lazy, per-project
     * fetch richer than {@link #listProjects}. The default composes the catalog head with {@link #branches}; a
     * production binding overrides it to add the head author/message and the ACL. Never part of the flat listing.
     */
    default RemoteProjectDetails details(SessionId session, String projectId) {
        VersionId head = listProjects(session).stream()
                .filter(project -> project.projectId().equals(projectId))
                .map(RemoteProject::head)
                .findFirst()
                .orElse(null);
        return new RemoteProjectDetails(projectId, head, "", "", branches(session, projectId), Map.of());
    }

    /**
     * The caller's role on a project, or {@code null} when it cannot be determined (the ACL is not readable, or no
     * grant exists) — used to gate role-sensitive actions like Delete-on-server. A lighter fetch than
     * {@link #details}: the default derives it from {@code details}, a production binding reads the ACL directly.
     * Callers treat {@code null} as "at most read access", never as elevated.
     */
    default Role roleOf(SessionId session, String projectId, String principal) {
        return details(session, projectId).roleOf(principal);
    }

    /**
     * Delete a project on the server (the flagged {@code deleteProject} extension). Requires ADMINISTER and a
     * typed confirmation equal to the project id; drops the version log, branches, and ACL.
     */
    void deleteProject(SessionId session, String projectId, String confirmation);

    /**
     * Export a project's full history as an opaque bundle (spec §13.4; requires ADMINISTER) — for backup/migration or
     * seeding another server. The default is unsupported; the HTTP binding implements it. {@link #importHistory}
     * consumes the same bytes.
     */
    default byte[] exportHistory(SessionId session, String projectId) {
        throw new UnsupportedOperationException("history export is not supported by this gateway");
    }

    /**
     * Import a history bundle as a new project {@code projectId} (the caller becomes its owner). The default is
     * unsupported; the HTTP binding implements it.
     */
    default void importHistory(SessionId session, String projectId, byte[] bundle) {
        throw new UnsupportedOperationException("history import is not supported by this gateway");
    }

    /**
     * Upload the project's metamodel content (Option B(i)) — opaque {@code .ecore} bytes the server stores but never
     * interprets, so a client that lacks the metamodel can fetch and register it. Requires ADMINISTER. The default is
     * unsupported; the HTTP binding implements it.
     */
    default void uploadMetamodel(SessionId session, String projectId, byte[] ecore) {
        throw new UnsupportedOperationException("metamodel upload is not supported by this gateway");
    }

    /**
     * The project's metamodel content (Option B(i)) as {@code .ecore} bytes, or {@code null} when none was uploaded.
     * Requires READ — a client fetches it on checkout when it cannot resolve the project's metamodel id. The default is
     * unsupported; the HTTP binding implements it.
     */
    default byte[] downloadMetamodel(SessionId session, String projectId) {
        throw new UnsupportedOperationException("metamodel download is not supported by this gateway");
    }

    /**
     * Publishes a metamodel into the <b>server-wide catalog</b> (Option B(ii)), keyed by nsURI and content-addressed —
     * so identical {@code .ecore} bytes are stored once no matter how many projects share the metamodel. Returns the
     * content hash. The default is unsupported; the HTTP binding implements it.
     */
    default String publishMetamodel(SessionId session, String nsUri, byte[] ecore) {
        throw new UnsupportedOperationException("metamodel catalog is not supported by this gateway");
    }

    /**
     * The catalog metamodel for {@code nsUri} (Option B(ii)) as {@code .ecore} bytes, or {@code null} when absent — a
     * client can fetch a metamodel server-wide by nsURI, not only per project. The default is unsupported; the HTTP
     * binding implements it.
     */
    default byte[] fetchCatalogMetamodel(SessionId session, String nsUri) {
        throw new UnsupportedOperationException("metamodel catalog is not supported by this gateway");
    }
}
