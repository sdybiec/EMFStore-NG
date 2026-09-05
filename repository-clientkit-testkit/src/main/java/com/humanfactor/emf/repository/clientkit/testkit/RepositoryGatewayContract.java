package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProject;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.Branch;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link RepositoryGateway} must satisfy (ADR 0004 conformance TCK). Extend it and
 * provide, from {@link #gateway()}, a catalog seeded with exactly {@link #PROJECT_A} and {@link #PROJECT_B} on the
 * default branch, plus a {@link #session()} that may administer them. The same cases pin the fake and the production
 * {@code HttpRepositoryGateway} to identical list / branches / delete behaviour, including the typed-confirmation guard.
 *
 * <h2>Why this covers the capability methods, which it did not</h2>
 * {@link RepositoryGateway} declares twelve members; this contract used to exercise four. The other eight — the ACL
 * read and the six metamodel/history capabilities — are {@code default} methods that <b>throw</b>, so an
 * implementation that simply inherited them was <em>fully conformant</em> under every run of this suite. Two did.
 * The fake this kit ships for downstream tests could not do metamodels or history at all, and the Hessian binding
 * inherited the history pair with a comment explaining that the port did not serve them — months after it started to.
 *
 * <p>So the suite could be satisfied by the absence of the thing it is about. It is now the definition of a
 * <b>complete</b> gateway, and every binding the kit ships is one. The interface keeps its throwing defaults, which
 * are for a third-party or reduced binding: such a binding compiles and fails predictably, and is simply not
 * conformant — which is a claim worth being able to make, and was not previously distinguishable from passing.
 */
public abstract class RepositoryGatewayContract {

    protected static final String PROJECT_A = "Alpha";
    protected static final String PROJECT_B = "Beta";
    /** The content-type {@link #PROJECT_A} is seeded with (ADR 0014) — pinned identically across bindings. */
    protected static final String CONTENT_TYPE_A = "emf:http://example.org/alpha/1.0";
    /** A namespace for the catalog cases. The server stores metamodels opaquely, so the bytes need not be Ecore. */
    protected static final String NS_URI = "http://example.org/alpha/1.0";
    protected static final byte[] METAMODEL = "<schema for alpha/>".getBytes(StandardCharsets.UTF_8);

    /** A gateway whose catalog contains exactly {@link #PROJECT_A} and {@link #PROJECT_B}. Same instance per test. */
    protected abstract RepositoryGateway gateway();

    /** A session that may READ and ADMINISTER the seeded projects. */
    protected abstract SessionId session();

    /** The principal {@link #session()} belongs to — the one that shared the seeded projects, so ADMIN on both. */
    protected abstract String principal();

    private List<String> projectIds() {
        return gateway().listProjects(session()).stream().map(RemoteProject::projectId).toList();
    }

    @Test
    void listProjectsReturnsTheCatalog() {
        List<String> ids = projectIds();
        assertTrue(ids.contains(PROJECT_A) && ids.contains(PROJECT_B), "listed: " + ids);
    }

    @Test
    void branchesIncludesTheDefaultBranch() {
        assertTrue(gateway().branches(session(), PROJECT_A).contains(Branch.DEFAULT));
    }

    @Test
    void detailsReportsTheHeadAndBranchesOfAProject() {
        RemoteProjectDetails details = gateway().details(session(), PROJECT_A);
        assertEquals(PROJECT_A, details.projectId());
        assertNotNull(details.head(), "a shared project has a head version");
        assertTrue(details.branches().contains(Branch.DEFAULT), "branches: " + details.branches());
    }

    @Test
    void detailsReportsTheContentType() {
        // ADR 0014: the content-type recorded at share is read back identically by every binding.
        assertEquals(CONTENT_TYPE_A, gateway().details(session(), PROJECT_A).contentType());
    }

    @Test
    void deleteProjectRemovesItFromTheCatalog() {
        gateway().deleteProject(session(), PROJECT_A, PROJECT_A);
        List<String> ids = projectIds();
        assertFalse(ids.contains(PROJECT_A), "deleted project is gone");
        assertTrue(ids.contains(PROJECT_B), "an unrelated project remains");
    }

    @Test
    void deleteRequiresAConfirmationEqualToTheProjectId() {
        assertThrows(RuntimeException.class, () -> gateway().deleteProject(session(), PROJECT_A, "wrong"));
        assertTrue(projectIds().contains(PROJECT_A), "a mistyped confirmation deletes nothing");
    }

    /**
     * The caller's own role, which gates role-sensitive actions like Delete-on-server. The seeded session shared both
     * projects, so it administers them; a principal with no grant is {@code null} rather than a guess, and callers
     * are documented to read {@code null} as "at most read access", never as elevated.
     */
    @Test
    void roleOfReportsTheCallersGrantAndNullForAStranger() {
        assertEquals(Role.ADMIN, gateway().roleOf(session(), PROJECT_A, principal()),
                "the principal that shared the project administers it");
        assertNull(gateway().roleOf(session(), PROJECT_A, "nobody"),
                "an ungranted principal has no role — null, which callers must not read as elevated");
    }

    /** Option B(i): a project's own metamodel attachment, uploaded and read back byte for byte. */
    @Test
    void aMetamodelAttachmentRoundTripsPerProject() {
        assertNull(gateway().downloadMetamodel(session(), PROJECT_A), "no attachment until one is uploaded");
        gateway().uploadMetamodel(session(), PROJECT_A, METAMODEL);
        assertArrayEquals(METAMODEL, gateway().downloadMetamodel(session(), PROJECT_A));
        assertNull(gateway().downloadMetamodel(session(), PROJECT_B),
                "an attachment belongs to one project — uploading to A must not answer for B");
    }

    /** Option B(ii): the server-wide catalog, keyed by nsURI and content-addressed. */
    @Test
    void theCatalogRoundTripsByNamespaceAndIsContentAddressed() {
        assertNull(gateway().fetchCatalogMetamodel(session(), NS_URI), "nothing published yet");
        String hash = gateway().publishMetamodel(session(), NS_URI, METAMODEL);
        assertNotNull(hash, "publishing returns the content hash");
        assertArrayEquals(METAMODEL, gateway().fetchCatalogMetamodel(session(), NS_URI));
        assertEquals(hash, gateway().publishMetamodel(session(), NS_URI, METAMODEL),
                "identical bytes are the same content, so republishing is idempotent and returns the same hash");
        assertNull(gateway().fetchCatalogMetamodel(session(), "http://example.org/absent"),
                "an unpublished namespace is absent, not an error");
    }

    /**
     * A namespace pointer is append-only: publishing <em>different</em> bytes under a namespace that already has some
     * is refused, and the published bytes do not move. Pinned here rather than only server-side because a fake that
     * accepted the repoint is the one downstream code gets written against.
     */
    @Test
    void repointingAPublishedNamespaceIsRefusedAndMovesNothing() {
        gateway().publishMetamodel(session(), NS_URI, METAMODEL);
        byte[] revised = "<schema for alpha, revised/>".getBytes(StandardCharsets.UTF_8);
        assertThrows(RuntimeException.class, () -> gateway().publishMetamodel(session(), NS_URI, revised),
                "a namespace that already publishes different bytes must refuse the repoint");
        assertArrayEquals(METAMODEL, gateway().fetchCatalogMetamodel(session(), NS_URI),
                "a refused repoint must leave the namespace on the bytes it already published");
    }

    /** Spec §13.4: a project's whole version graph out as an opaque bundle, and back as a new project. */
    @Test
    void aHistoryExportsAndReimportsAsANewProject() {
        byte[] bundle = gateway().exportHistory(session(), PROJECT_A);
        assertNotNull(bundle);
        assertTrue(bundle.length > 0, "an exported history must carry the version graph, not nothing");

        gateway().importHistory(session(), "Alpha-copy", bundle);
        assertTrue(projectIds().contains("Alpha-copy"), "the re-materialised project joins the catalog");
        assertEquals(gateway().details(session(), PROJECT_A).head(),
                gateway().details(session(), "Alpha-copy").head(),
                "...standing at the head it was exported from, so the bundle re-materialised rather than arrived");
    }
}
