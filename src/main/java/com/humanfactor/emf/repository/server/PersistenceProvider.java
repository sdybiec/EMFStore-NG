package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * Storage seam for the versioning engine (spec §12). Persists project histories as an
 * append-only set of {@link Version}s plus their {@link Branch} heads.
 *
 * <p>The primary implementation is {@link InMemoryPersistenceProvider} (change-package
 * log + snapshots kept in memory). A file-per-partition or database-backed provider is
 * an extension point (spec §12, §14.4) implementing this same interface.
 */
public interface PersistenceProvider {

    boolean hasProject(String projectId);

    /** The ids of all stored projects. */
    List<String> projectIds();

    /** Creates a new project history rooted at {@code root} on the default branch. */
    void createProject(String projectId, Version root);

    /** Appends a version and links it to its predecessor's {@code next} list. */
    void append(String projectId, Version version);

    /** The version for an id. */
    Version version(String projectId, VersionId id);

    /** All versions of a project (unordered). */
    List<Version> versions(String projectId);

    /** Number of versions stored for a project (drives version numbering/snapshots). */
    int versionCount(String projectId);

    /** The branches of a project. */
    List<Branch> branches(String projectId);

    /** A branch by name, or {@code null} if absent. */
    Branch branch(String projectId, String name);

    /** Registers a new branch. */
    void addBranch(String projectId, Branch branch);

    /** Advances a branch's head (persisted through the provider). */
    void setBranchHead(String projectId, String branchName, VersionId head);
}
