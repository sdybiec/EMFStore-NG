package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The pluggable server-facing substrate a {@link ClientActor} talks to (design note §"Option 1 — the substrate"): the
 * two things an actor needs — a checkout (of head, and of a specific version for crash recovery) and the
 * {@link RepositoryEndpoint} its {@code SynchronizationController} drives — behind one seam, so the <em>same</em> actor
 * and the <em>same</em> scenario run against an in-process {@link RepositoryService} (Tier&nbsp;A) or a real
 * {@link RepositoryHttpClient} over Jetty (Tier&nbsp;C). Both {@code RepositoryService} and {@code RepositoryHttpClient}
 * already expose these; this only unifies the two shapes {@code checkout} takes.
 *
 * <p>Tier&nbsp;H ({@link #forHessian}) is the same seam again over the binary transport, and it is the reason this
 * interface is worth having rather than two runners with a shared body: adding a substrate is one method, so the
 * question "does this scenario converge over that wire too?" costs a factory rather than a rewrite.
 */
interface Backend {

    /** Checks out the head of the default branch. */
    CheckoutResult checkout(String projectId);

    /** Checks out a specific version (the crash-recovery base fetch). */
    CheckoutResult checkoutVersion(String projectId, VersionId version);

    /** The optimistic-sync endpoint the actor's {@code SynchronizationController} commits/updates through. */
    RepositoryEndpoint endpoint();

    /** Tier A: an in-process service every actor shares (its own reads/writes are the whole client↔server path). */
    static Backend forService(RepositoryService service) {
        return new Backend() {
            @Override public CheckoutResult checkout(String projectId) {
                return service.checkout(projectId);
            }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return service.checkoutVersion(projectId, version);
            }
            @Override public RepositoryEndpoint endpoint() {
                return service;
            }
        };
    }

    /**
     * Tier H: one {@link VellumHessianClient} per actor, so every checkout/commit/update crosses the <b>binary</b>
     * codec and its session.
     *
     * <p>A different codec from Tier C, which is the whole point: the Hessian path marshals {@code ChangePackage}s,
     * {@code Snapshot}s and {@code Version}s through hand-rolled record and enum serializers behind a type
     * allowlist, where the JSON path uses the wire codecs. Everything previously proven about those serializers was
     * proven one call at a time.
     *
     * <p>{@code sync()} rather than a bare proxy, for the reason recorded on {@code HessianRpcClient}: the
     * token-carrying commit is a default method, and only that class overrides it.
     */
    static Backend forHttp(RepositoryHttpClient client) {
        return new Backend() {
            @Override public CheckoutResult checkout(String projectId) {
                return client.checkout(projectId, Branch.DEFAULT);
            }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return client.checkoutVersion(projectId, version);
            }
            @Override public RepositoryEndpoint endpoint() {
                return client;
            }
        };
    }

    static Backend forHessian(VellumHessianClient client) {
        return new Backend() {
            @Override public CheckoutResult checkout(String projectId) {
                return client.checkout(projectId, Branch.DEFAULT);
            }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return client.checkoutVersion(projectId, version);
            }
            @Override public RepositoryEndpoint endpoint() {
                return client.sync();
            }
        };
    }
}
