package com.humanfactor.emf.emfstore.server;

import com.humanfactor.emf.emfstore.change.ChangePackage;
import com.humanfactor.emf.emfstore.change.LogMessage;
import com.humanfactor.emf.emfstore.model.Project;
import com.humanfactor.emf.emfstore.operation.AbstractOperation;
import com.humanfactor.emf.emfstore.version.Branch;
import com.humanfactor.emf.emfstore.version.Version;
import com.humanfactor.emf.emfstore.version.VersionId;

import java.util.List;

/**
 * Service-interface skeleton (spec §3.1, §6.3): the remote-facing operations a client
 * calls — share, checkout, history, resolve, getChanges — delegating to the
 * {@link VersioningEngine}.
 *
 * <p>Authentication/authorization (spec §10), the optimistic commit/update/sync
 * protocols (spec §7), and trust-boundary validation (spec §14.1) wrap these calls in
 * later phases.
 */
public final class RepositoryService {

    /** Result of a checkout: a materialized project at a given version/branch. */
    public record CheckoutResult(Project project, VersionId version, String branch) {
    }

    private final VersioningEngine engine;

    public RepositoryService(VersioningEngine engine) {
        this.engine = engine;
    }

    public RepositoryService(PersistenceProvider provider) {
        this(new VersioningEngine(provider));
    }

    /** Shares a project, returning the created root version (v0). */
    public Version share(String projectId, Project initial, LogMessage log) {
        return engine.share(projectId, initial, log);
    }

    /** Checks out the head of the default branch. */
    public CheckoutResult checkout(String projectId) {
        return checkout(projectId, Branch.DEFAULT);
    }

    /** Checks out the head of the named branch. */
    public CheckoutResult checkout(String projectId, String branchName) {
        Branch branch = engine.requireBranch(projectId, branchName);
        return new CheckoutResult(engine.resolve(projectId, branch.head()), branch.head(), branchName);
    }

    /** Checks out a specific version. */
    public CheckoutResult checkoutVersion(String projectId, VersionId version) {
        return new CheckoutResult(engine.resolve(projectId, version), version, null);
    }

    /** Commits a change package to a branch head (low-level; optimistic protocol in Phase 3). */
    public Version commit(String projectId, String branchName, ChangePackage cp, LogMessage log) {
        return engine.commit(projectId, branchName, cp, log);
    }

    public Project resolve(String projectId, VersionId version) {
        return engine.resolve(projectId, version);
    }

    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        return engine.getChanges(projectId, from, to);
    }

    public List<Version> getHistory(String projectId, String branchName) {
        return engine.history(projectId, branchName);
    }

    public List<Branch> getBranches(String projectId) {
        return engine.branches(projectId);
    }
}
