package com.humanfactor.emf.repository.clientkit.repo;

import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.version.VersionId;
import java.util.List;
import java.util.Map;

/**
 * The properties of a project as it exists on a server — what the Model Repositories view shows in its
 * <em>Project properties</em> dialog (drill-down {@code vellum-rcp-share-checkout.md} §7). Richer than the
 * catalog's {@link RemoteProject}, so it is fetched <em>lazily</em> (on demand, per project) rather than as part
 * of the flat catalog listing, which already does one head lookup per project.
 *
 * <p>All fields beyond {@code projectId}, {@code head}, and {@code branches} are best-effort: {@code headAuthor}
 * and {@code headMessage} come from the head version's history entry (empty when the history is unavailable), and
 * {@code grants} is the project ACL, which a non-administrator may not be permitted to read (then empty). This
 * lets the dialog degrade gracefully instead of failing.
 *
 * <p>{@code metamodelId} is the canonical id of the metamodel the project conforms to (ADR 0008), recorded at share
 * time — {@code null} for a project shared before it was recorded (a legacy project), where the workbench falls back
 * to prompting. {@code contentType} is its metamodel-neutral generalization (ADR 0014), also recorded at share and
 * {@code null} when none was.
 */
public record RemoteProjectDetails(
        String projectId,
        VersionId head,
        String headAuthor,
        String headMessage,
        List<String> branches,
        Map<String, Role> grants,
        String metamodelId,
        String contentType) {

    /** Backward-compatible construction for a project whose metamodel id and content-type are unknown. */
    public RemoteProjectDetails(String projectId, VersionId head, String headAuthor, String headMessage,
                                List<String> branches, Map<String, Role> grants) {
        this(projectId, head, headAuthor, headMessage, branches, grants, null, null);
    }

    /** Backward-compatible construction for a project whose content-type is unknown (metamodel id only, ADR 0008). */
    public RemoteProjectDetails(String projectId, VersionId head, String headAuthor, String headMessage,
                                List<String> branches, Map<String, Role> grants, String metamodelId) {
        this(projectId, head, headAuthor, headMessage, branches, grants, metamodelId, null);
    }

    /** The number of branches the project has on the server. */
    public int branchCount() {
        return branches.size();
    }

    /** The caller's role on this project, or {@code null} when unknown (ACL not readable) or no grant exists. */
    public Role roleOf(String principal) {
        return grants.get(principal);
    }
}
