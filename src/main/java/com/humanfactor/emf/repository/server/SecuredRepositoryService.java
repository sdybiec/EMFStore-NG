package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.security.Action;
import com.humanfactor.emf.repository.security.AuthorizationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.Session;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.LockManager.LockToken;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * Guards every {@link RepositoryService} call with authentication and authorization
 * (spec §10): each method carries a {@link SessionId}, which is resolved to a live
 * {@link Session} and checked against the required {@link Action} for the project before
 * the call is delegated. Sharing a project grants its owner {@code ADMIN}.
 */
public final class SecuredRepositoryService {

    private final RepositoryService delegate;
    private final SessionManager sessions;
    private final AuthorizationStrategy authorization;
    private IdentityQuota identityQuota = new UnlimitedIdentityQuota();
    private CommitQuota tenantQuota = new UnlimitedCommitQuota();
    private TenantResolver tenantResolver = new SingleTenantResolver();

    public SecuredRepositoryService(RepositoryService delegate, SessionManager sessions,
                                    AuthorizationStrategy authorization) {
        this.delegate = delegate;
        this.sessions = sessions;
        this.authorization = authorization;
    }

    /**
     * Enforces an identity-keyed commit quota (spec §13.2, §14.7): every commit is reserved against
     * the authenticated caller's cumulative budget before it is applied and confirmed only once it
     * lands, so a rejected commit consumes nothing. Defaults to {@link UnlimitedIdentityQuota} (off).
     */
    public SecuredRepositoryService withIdentityQuota(IdentityQuota identityQuota) {
        this.identityQuota = identityQuota;
        return this;
    }

    /**
     * Enforces a tenant-level commit quota (spec §13.2, §14.7): every commit is also reserved
     * against the aggregate budget of the caller's tenant (as mapped by {@code tenantResolver}), so
     * a commit that fits the caller's own budget can still be rejected because the tenant's shared
     * ceiling is exhausted. Layered on top of the identity quota — both must admit the commit, and
     * both are refunded if it is rejected. Defaults to {@link UnlimitedCommitQuota} (off).
     */
    public SecuredRepositoryService withTenantQuota(CommitQuota tenantQuota, TenantResolver tenantResolver) {
        this.tenantQuota = tenantQuota;
        this.tenantResolver = tenantResolver;
        return this;
    }

    /** The authenticated caller's confirmed identity-quota usage (spec §13.2) — for admin/metrics. */
    public QuotaUsage quotaUsage(SessionId sid) {
        return identityQuota.usage(sessions.resolve(sid).username());
    }

    /** The confirmed usage of the caller's tenant against the tenant quota (spec §13.2). */
    public QuotaUsage tenantQuotaUsage(SessionId sid) {
        return tenantQuota.usage(tenantResolver.tenantOf(sessions.resolve(sid).username()));
    }

    /** Shares a project; the authenticated caller becomes its ADMIN (spec §6.1). */
    public Version share(SessionId sid, String projectId, Project initial, LogMessage log) {
        Session session = sessions.resolve(sid); // must be authenticated
        Version root = delegate.share(projectId, initial, log);
        authorization.grantOwner(projectId, session.username());
        return root;
    }

    public CheckoutResult checkout(SessionId sid, String projectId) {
        guard(sid, projectId, Action.READ);
        return delegate.checkout(projectId);
    }

    public CheckoutResult checkout(SessionId sid, String projectId, String branch) {
        guard(sid, projectId, Action.READ);
        return delegate.checkout(projectId, branch);
    }

    public CheckoutResult checkoutVersion(SessionId sid, String projectId, VersionId version) {
        guard(sid, projectId, Action.READ);
        return delegate.checkoutVersion(projectId, version);
    }

    public Project resolve(SessionId sid, String projectId, VersionId version) {
        guard(sid, projectId, Action.READ);
        return delegate.resolve(projectId, version);
    }

    public List<AbstractOperation> getChanges(SessionId sid, String projectId, VersionId from, VersionId to) {
        guard(sid, projectId, Action.READ);
        return delegate.getChanges(projectId, from, to);
    }

    public List<Version> getHistory(SessionId sid, String projectId, String branch) {
        guard(sid, projectId, Action.READ);
        return delegate.getHistory(projectId, branch);
    }

    public List<Branch> getBranches(SessionId sid, String projectId) {
        guard(sid, projectId, Action.READ);
        return delegate.getBranches(projectId);
    }

    public VersionId headOf(SessionId sid, String projectId, String branch) {
        guard(sid, projectId, Action.READ);
        return delegate.headOf(projectId, branch);
    }

    public Version commit(SessionId sid, String projectId, String branch, VersionId expectedBase,
                          ChangePackage cp, LogMessage log) {
        return commit(sid, projectId, branch, expectedBase, cp, log, null);
    }

    /**
     * Optimistic commit carrying an idempotency token (spec §14.3): a retry that presents the
     * same {@link CommitToken} returns the already-committed version instead of appending a
     * duplicate, giving exactly-once semantics under network loss. A {@code null} token behaves
     * like the plain optimistic commit.
     */
    public Version commit(SessionId sid, String projectId, String branch, VersionId expectedBase,
                          ChangePackage cp, LogMessage log, CommitToken token) {
        Session session = guard(sid, projectId, Action.WRITE);
        String user = session.username();
        int operations = cp.size();
        // Reserve against both the caller's identity budget and the caller's tenant budget; confirm
        // only if the commit actually lands. A rejected commit (e.g. stale base) or an exhausted
        // tenant ceiling releases every reservation, so nothing is charged unless the commit sticks.
        CommitQuota.Reservation identityReservation = identityQuota.reserve(user, operations);
        CommitQuota.Reservation tenantReservation;
        try {
            tenantReservation = tenantQuota.reserve(tenantResolver.tenantOf(user), operations);
        } catch (RuntimeException tenantOverBudget) {
            identityReservation.cancel(); // the identity hold must not linger when the tenant refuses
            throw tenantOverBudget;
        }
        try {
            Version v = delegate.commit(projectId, branch, expectedBase, cp, log, user, token);
            identityReservation.confirm();
            tenantReservation.confirm();
            return v;
        } catch (RuntimeException e) {
            identityReservation.cancel();
            tenantReservation.cancel();
            throw e;
        }
    }

    public Branch createBranch(SessionId sid, String projectId, VersionId from, String name) {
        guard(sid, projectId, Action.WRITE);
        return delegate.createBranch(projectId, from, name);
    }

    public LockToken acquireLock(SessionId sid, String projectId) {
        Session session = guard(sid, projectId, Action.WRITE);
        return delegate.acquireLock(projectId, session.username());
    }

    public void releaseLock(SessionId sid, String projectId, LockToken token) {
        guard(sid, projectId, Action.WRITE);
        delegate.releaseLock(projectId, token);
    }

    /** Assigns a role to a user — requires ADMIN on the project (spec §13.2). */
    public void grantAccess(SessionId sid, String projectId, String targetUser, Role role) {
        guard(sid, projectId, Action.ADMINISTER);
        authorization.grant(projectId, targetUser, role);
    }

    private Session guard(SessionId sid, String projectId, Action action) {
        Session session = sessions.resolve(sid);
        authorization.authorize(session, projectId, action);
        return session;
    }
}
