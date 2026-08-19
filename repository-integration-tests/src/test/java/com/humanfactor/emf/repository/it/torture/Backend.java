package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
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

    /** Tier C: one HTTP client per actor, so every checkout/commit/update crosses the wire codecs and its session. */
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
}
