package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;

/**
 * Resolves the repository surface a caller may drive, from the credential their request carried — the seam that
 * lets an optional transport binding ({@link EmbeddedServerProvider}) authenticate without the core knowing what
 * the server tier's guard looks like.
 *
 * <p>It exists because the alternative signature is a trap. Handing a transport one ready-made
 * {@link RepositoryEndpoint} at boot means the transport serves that <em>one</em> endpoint to everyone who
 * connects: there is no per-call identity to enforce against, so the port is only as safe as the endpoint it was
 * handed, and passing the unguarded service is a silent choice that looks exactly like passing the guarded one.
 * Resolving per request makes the caller's identity the input it has to be, and makes serving everyone the same
 * surface something a deployment has to ask for by name — {@link #fixed}.
 *
 * <p>A resolver never returns {@code null}. A credential that is missing, unknown or expired still yields an
 * endpoint; that endpoint throws when it is called. Refusing this way rather than at resolution time lets the
 * refusal travel the transport's own error path — as a Hessian fault carrying the real
 * {@code AuthenticationException}, say, rather than a bare transport-level status the client has to guess at.
 */
@FunctionalInterface
public interface EndpointResolver {

    /**
     * The endpoint a caller presenting {@code credential} may drive; {@code credential} is null when the request
     * carried none. Never null — an unauthenticated caller gets an endpoint that refuses every call.
     */
    RepositoryEndpoint resolve(String credential);

    /**
     * Serves one endpoint to every caller, whatever credential they present — <b>no authentication and no
     * authorization</b>. For an in-process or single-tenant embedding where the transport is not a trust
     * boundary. Never for a socket that anything untrusted can reach.
     */
    static EndpointResolver fixed(RepositoryEndpoint endpoint) {
        return credential -> endpoint;
    }
}
