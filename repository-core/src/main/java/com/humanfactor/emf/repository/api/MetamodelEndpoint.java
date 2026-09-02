package com.humanfactor.emf.repository.api;

import java.util.List;

/**
 * The metamodel surface: the Ecore a project's models conform to (ADR 0008), its metamodel-neutral content type
 * (ADR 0014), and the node's shared metamodel catalog keyed by namespace URI.
 *
 * <p>Split from {@link ProjectManagementEndpoint} because the catalog is node-scoped rather than project-scoped
 * — half of these take no project at all — and because an RPC binding serves one interface per endpoint, so the
 * split is also what keeps each dispatched surface small enough to read.
 *
 * <p>The same wire constraints as {@link ProjectManagementEndpoint} apply, and they show here most plainly:
 * every "may be absent" answer is a {@code null} rather than an {@code Optional}, which the encoder rejects, and
 * {@link #catalogNsUris()} returns a {@link List} because a {@code Set} is re-read as a list and would break the
 * call at the client's cast.
 */
public interface MetamodelEndpoint {

    /**
     * The project's recorded metamodel <em>id</em> (ADR 0008) — the schema it declares itself to conform to —
     * or null for a project that records none. Set when the project is shared, <b>not</b> by
     * {@link #uploadMetamodel}: the id and the Ecore content are separate facts, and a project can carry either
     * without the other.
     */
    String metamodelOf(String projectId);

    /** The project's recorded content type, or null when it records none. */
    String contentTypeOf(String projectId);

    /**
     * Stores the project's metamodel <em>content</em> — opaque {@code .ecore} bytes. Requires ADMINISTER on the
     * project, since the metamodel defines the shape of every model in it. Does not set {@link #metamodelOf};
     * see there.
     */
    void uploadMetamodel(String projectId, byte[] ecore);

    /** The project's metamodel Ecore, or null when it has none. */
    byte[] downloadMetamodel(String projectId);

    /** Every namespace URI in the node's catalog. */
    List<String> catalogNsUris();

    /** The catalogued Ecore for {@code nsUri}, or null when it is not catalogued. */
    byte[] catalogMetamodel(String nsUri);

    /** The content hash of the catalogued Ecore for {@code nsUri}, or null when it is not catalogued. */
    String catalogMetamodelHash(String nsUri);

    /** Publishes an Ecore into the catalog under {@code nsUri}, returning its content hash. */
    String putCatalogMetamodel(String nsUri, byte[] ecore);
}
