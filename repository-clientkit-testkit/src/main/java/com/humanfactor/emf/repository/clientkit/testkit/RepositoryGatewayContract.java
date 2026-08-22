package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProject;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.Branch;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The behavioural contract every {@link RepositoryGateway} must satisfy (ADR 0004 conformance TCK). Extend it and
 * provide, from {@link #gateway()}, a catalog seeded with exactly {@link #PROJECT_A} and {@link #PROJECT_B} on the
 * default branch, plus a {@link #session()} that may administer them. The same cases pin the fake and the production
 * {@code HttpRepositoryGateway} to identical list / branches / delete behaviour, including the typed-confirmation guard.
 */
public abstract class RepositoryGatewayContract {

    protected static final String PROJECT_A = "Alpha";
    protected static final String PROJECT_B = "Beta";
    /** The content-type {@link #PROJECT_A} is seeded with (ADR 0014) — pinned identically across bindings. */
    protected static final String CONTENT_TYPE_A = "emf:http://example.org/alpha/1.0";

    /** A gateway whose catalog contains exactly {@link #PROJECT_A} and {@link #PROJECT_B}. Same instance per test. */
    protected abstract RepositoryGateway gateway();

    /** A session that may READ and ADMINISTER the seeded projects. */
    protected abstract SessionId session();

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
}
