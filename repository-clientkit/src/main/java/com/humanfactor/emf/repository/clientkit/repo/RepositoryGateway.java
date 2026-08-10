package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.security.SessionId;
import java.util.List;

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
 */
public interface RepositoryGateway {

    /** Projects the session may READ, each with its trunk head (the flagged {@code listProjects} extension). */
    List<RemoteProject> listProjects(SessionId session);

    /** Branch names for a project (existing {@code client.branches}). */
    List<String> branches(SessionId session, String projectId);

    /**
     * Delete a project on the server (the flagged {@code deleteProject} extension). Requires ADMINISTER and a
     * typed confirmation equal to the project id; drops the version log, branches, and ACL.
     */
    void deleteProject(SessionId session, String projectId, String confirmation);
}
