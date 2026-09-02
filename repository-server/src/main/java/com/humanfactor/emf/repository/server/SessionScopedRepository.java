package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

/**
 * One authenticated caller's view of the guarded repository: a {@link RepositoryEndpoint} (and
 * {@link SnapshotSource}) that carries a fixed {@link SessionId} into every {@link SecuredRepositoryService}
 * call. It is what lets a transport whose wire has no room for a session argument — Hessian RPC dispatches the
 * bare {@code RepositoryEndpoint} interface — still be guarded: the transport authenticates the request, binds
 * the session here, and the resulting endpoint serves exactly that one call.
 *
 * <p>The {@code owner} argument the transport-neutral interface carries is <b>ignored</b>, deliberately and per
 * {@link RepositoryEndpoint}'s own contract: over an authenticated transport the lock owner and the commit
 * author are the session's principal, not a string the caller chose. Honouring it would let any authenticated
 * peer take a lock in someone else's name.
 */
public final class SessionScopedRepository implements RepositoryEndpoint, SnapshotSource {

    private final SecuredRepositoryService secured;
    private final SessionId session;

    public SessionScopedRepository(SecuredRepositoryService secured, SessionId session) {
        this.secured = secured;
        this.session = session;
    }

    /**
     * An {@link EndpointResolver} over {@code secured}: a request's credential becomes the session every call it
     * makes is checked against, and a request that carried none gets an endpoint that refuses — with the same
     * {@code missing X-Session-Id} the JSON port raises, so one wrong answer does not read as two different
     * problems depending on which port a client happened to hit.
     */
    public static EndpointResolver resolver(SecuredRepositoryService secured) {
        return credential -> credential == null || credential.isEmpty()
                ? unauthenticated("missing " + TransportHeaders.SESSION)
                : new SessionScopedRepository(secured, new SessionId(credential));
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner) {
        return secured.commit(session, projectId, branch, expectedBase, changePackage, log);
    }

    @Override
    public Version commit(String projectId, String branch, VersionId expectedBase,
                          ChangePackage changePackage, LogMessage log, String owner, CommitToken token) {
        return secured.commit(session, projectId, branch, expectedBase, changePackage, log, token);
    }

    @Override
    public VersionId headOf(String projectId, String branch) {
        return secured.headOf(session, projectId, branch);
    }

    @Override
    public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
        return secured.getChanges(session, projectId, from, to);
    }

    @Override
    public LockToken acquireLock(String projectId, String owner) {
        return secured.acquireLock(session, projectId);
    }

    @Override
    public void releaseLock(String projectId, LockToken token) {
        secured.releaseLock(session, projectId, token);
    }

    @Override
    public CheckoutResult checkout(String projectId, String branch) {
        return secured.checkout(session, projectId, branch);
    }

    @Override
    public CheckoutResult checkoutVersion(String projectId, VersionId version) {
        return secured.checkoutVersion(session, projectId, version);
    }

    private static RepositoryEndpoint unauthenticated(String why) {
        return new Unauthenticated(why);
    }

    /**
     * The endpoint handed to a caller who presented no credential: every method throws. The refusal is deferred
     * to the call rather than raised at resolution so it travels the transport's own error path — over Hessian
     * RPC that means a fault carrying the real {@link AuthenticationException}, which the client re-throws as
     * itself, instead of a bare HTTP status the client would surface as a connection failure.
     *
     * <p>It implements {@link SnapshotSource} too, so a checkout without a credential is refused as
     * <em>unauthenticated</em> rather than as a transport that cannot serve snapshots — the same answer the
     * caller would get for any other call, instead of one that invites them to look for a routing problem.
     */
    private record Unauthenticated(String why) implements RepositoryEndpoint, SnapshotSource {

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            throw new AuthenticationException(why);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            throw new AuthenticationException(why);
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            throw new AuthenticationException(why);
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            throw new AuthenticationException(why);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            throw new AuthenticationException(why);
        }

        @Override
        public CheckoutResult checkout(String projectId, String branch) {
            throw new AuthenticationException(why);
        }

        @Override
        public CheckoutResult checkoutVersion(String projectId, VersionId version) {
            throw new AuthenticationException(why);
        }
    }
}
