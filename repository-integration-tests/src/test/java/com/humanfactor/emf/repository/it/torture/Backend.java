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

    /**
     * Whether this substrate can kill the <b>server</b> an actor is talking to, mid-request.
     *
     * <h2>Why the fault lives on this seam and not on the actor</h2>
     * Every other fault the harness injects is the client's own — it closes its space, or loses power inside its
     * own durable writes — and an actor can do those to itself whatever it is talking to. A node death is not the
     * actor's to perform: it is a property of what is on the other end. One in-process {@code RepositoryService}
     * shared by every actor (Tier&nbsp;A) has no node to kill that would not kill the whole world, and an HTTP
     * client (Tier&nbsp;C) is talking to a server this JVM does not own the database of. Only the JDBC fleet
     * (Tier&nbsp;D) has a machine that can stop while its neighbours carry on, which is the fault worth injecting.
     *
     * <p>So the axis is declared here and defaults to off, and a scenario that asks for node deaths against a tier
     * that has none gets a no-op rather than a pretend one. The run's own tally is what keeps that honest: a test
     * asserting on node deaths fails on a substrate that cannot produce them, instead of passing vacuously.
     */
    default boolean canKillNode() {
        return false;
    }

    /**
     * Arms this actor's node to stop after {@code statements} more database statements — mid-request, wherever
     * that lands. A no-op unless {@link #canKillNode()}.
     */
    default void armNodeDeath(int statements) {
        // no node to kill on this substrate
    }

    /**
     * Replaces this actor's dead node with a freshly started one on the same shared database — the operator
     * restarting the process, or a load balancer routing to a machine that is up.
     *
     * <p>A restart rather than a resurrection: the new node has none of the dead one's memory, which is the point.
     * Any per-node state that was load-bearing rather than merely cached is gone, and the run then says whether
     * the fleet noticed. A no-op unless {@link #canKillNode()}.
     */
    default void restartNode() {
        // no node to restart on this substrate
    }

    /** Whether this actor's node has actually died and not yet been restarted — the axis's anti-vacuity witness. */
    default boolean nodeDied() {
        return false;
    }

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
