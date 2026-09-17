package com.humanfactor.emf.repository.api;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;
import java.util.Map;

/**
 * Everything about a project that is not the sync loop: creating and removing it, its branches, tags and
 * history, merge commits, and who may touch it. {@link RepositoryEndpoint} is deliberately the small contract a
 * {@code SynchronizationController} drives; this is the surface a client needs around it, and it exists as a
 * separate interface because an RPC binding dispatches one interface per endpoint — so the split is what lets a
 * binding expose this without widening the sync contract every client already implements.
 *
 * <p>Like {@code RepositoryEndpoint}, it names no caller: over an authenticated transport the actor is the
 * session's principal, and the server ignores any identity the wire suggests.
 *
 * <h2>Wire constraints these signatures obey</h2>
 * They are not stylistic. Measured against the Hessian dialect's serializers and type allowlist:
 * <ul>
 *   <li><b>No {@link java.util.Optional}.</b> It is not {@code Serializable} and the encoder refuses it
 *       outright, so an absent value is {@code null} here. The service layer's {@code Optional} returns are
 *       unwrapped at the binding.</li>
 *   <li><b>No {@link java.util.Set}.</b> A set is re-read as a list, so a {@code Set}-typed return would hand
 *       the caller a {@code ClassCastException} rather than a value. Collections are declared as
 *       {@link List} / {@link Map}, never as an implementation type.</li>
 *   <li><b>No overloads and no {@code default} methods.</b> RPC dispatch is by method name, and a skeleton
 *       serves only an interface's <em>declared</em> methods — a default is silently not dispatched, which is
 *       how the sync contract's idempotency token came to be dropped on this wire. Each operation therefore has
 *       exactly one signature, the widest one, with {@code null} for what a caller does not care about.</li>
 * </ul>
 */
public interface ProjectManagementEndpoint {

    /**
     * Creates a project from an initial model and grants its creator ownership;
     * {@code metamodelId}, {@code contentType} and {@code containmentFeatures} may be null. The whole initial
     * model travels in one message, so a large seed belongs on the streaming routes instead.
     *
     * <p>{@code containmentFeatures} publishes the project's containment policy (spec §8.5) — the feature names
     * holding parent→child edges, comma-separated — so the server's soft-conflict checks can walk real edges
     * without parsing a metamodel it deliberately stores as opaque bytes.
     *
     * <p><b>Widened rather than overloaded</b>, per this interface's contract above: an overload is not
     * dispatched by name, and the JSON transport's equivalent addition is an optional key on a map, which has
     * no analogue here. A caller with no metamodel passes {@code null} and the node falls back to its configured
     * set, exactly as before.
     */
    Version share(String projectId, Project initial, LogMessage log, String metamodelId, String contentType,
                  String containmentFeatures);

    /** The projects the caller may see. */
    List<String> listProjects();

    /** Deletes a project irreversibly; {@code confirmation} must match the project id. */
    void deleteProject(String projectId, String confirmation);

    /** The project's branches. */
    List<Branch> branches(String projectId);

    /** Opens a branch named {@code name} at {@code from}. */
    Branch createBranch(String projectId, VersionId from, String name);

    /**
     * The branch's versions, oldest first, as summaries — id, branch, author, message, operation count,
     * snapshot flag, parents and tags.
     *
     * <p>Summaries rather than {@link Version} objects, and that is a wire decision rather than a taste one: a
     * {@code Version} carries its whole {@code ChangePackage} and any materialised snapshot, so returning them
     * would ship every operation in the project's history to answer a question about ids and authors. Same rows
     * the JSON route returns, built by the same {@code VersionSummaries} helper.
     */
    List<VersionSummary> history(String projectId, String branch);

    /**
     * A merge commit: as an ordinary commit, but the new version also records {@code mergedFrom} as a second
     * parent. Separate from {@code RepositoryEndpoint.commit} rather than an overload of it — see the wire
     * constraints above.
     */
    Version commitMerge(String projectId, String branch, VersionId expectedBase, VersionId mergedFrom,
                        ChangePackage changePackage, LogMessage log);

    /**
     * The project's full history as one opaque bundle (spec §13.4) — ADMINISTER-gated, since it extracts the
     * whole version graph.
     *
     * <p><b>A buffered {@code byte[]}, deliberately.</b> This surface was kept off the binary port for a while
     * on the ground that a bulk byte transfer belongs on a streaming route rather than in an RPC return value.
     * Two things were wrong with that. There is no streaming route it belongs on — the JSON port base64-wraps
     * the same bundle in a JSON body — and the underlying service materialises the bundle whole before a byte
     * moves, so a streaming transport could not have fed one incrementally without rewriting the version log,
     * the codec and the integrity chain beneath it.
     *
     * <p>What settles it is that this is the <em>better</em> of the two wires for the job: Hessian carries a
     * {@code byte[]} as a native chunked binary, where the JSON route base64-encodes it — about a third smaller,
     * with no encode/decode at either end.
     */
    byte[] exportHistory(String projectId);

    /**
     * Re-materialises a history bundle as a new project, with the caller as its owner (the {@code share}
     * precedent: there is no prior ACL to authorise against).
     *
     * <p>The inbound direction is the one that needs a ceiling, and it cannot have one here. An RPC skeleton
     * deserialises the whole argument graph <em>before</em> it invokes anything, so by the time this method
     * exists the bundle is already in server heap; a cap would have to live inside the deserialiser. The
     * transport applies one instead, on the request stream, before any of this is reached — see
     * {@code VellumHessianServlet}. This javadoc records why that ceiling is at the transport and not here.
     */
    void importHistory(String projectId, byte[] bundle);

    /** The project's tags, by name. */
    Map<String, VersionId> tags(String projectId);

    /** Names {@code version} as {@code name}. */
    void tag(String projectId, VersionId version, String name);

    /** Removes a tag; true when one was removed. */
    boolean removeTag(String projectId, String name);

    /** Who holds which role on the project. */
    Map<String, Role> listGrants(String projectId);

    /** Grants {@code username} a role on the project. */
    void grantRole(String projectId, String username, Role role);

    /** Revokes {@code username}'s role on the project. */
    void revokeRole(String projectId, String username);
}
