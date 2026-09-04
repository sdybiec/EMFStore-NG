package com.humanfactor.emf.repository.transport.hessian;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.protocol.RequestCounters;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The refusals this port issues below the level any client models: {@code 501} on both servlets, {@code 400} on
 * the stream route, and {@code 405} on a route reached with the wrong method — each with the counter it moves.
 *
 * <h2>Why these needed a test of their own</h2>
 * {@code HessianPortCountersTest} states in prose that "the HTTP-level refusals this port does issue (429, 503,
 * 501, 401, 403, 404, 405) are counted". Six of those seven had a case. <b>{@code 501} had none on either
 * servlet</b> — an enumeration in a comment, one member of which nothing checked, which is the same shape as the
 * {@code RateLimitKey} claim that turned out to be true and unproven.
 *
 * <p>The {@code 405} is not only untested but was, on the checkout route, <b>wrong</b>. Counting lived in the
 * private method {@code doGet} dispatches to, so a {@code POST} to {@code /checkout} fell through to
 * {@code HttpServlet}'s own {@code 405} and appeared in no counter at all — while the RPC servlet counted the
 * identical refusal as a request and an error. Under-reporting, in the one direction the counters exist to
 * prevent, on the route this suite had just finished proving was counted.
 *
 * <h2>Why a bare HttpClient rather than the bindings</h2>
 * These are answers a client is <em>not</em> supposed to receive, so no client models them: a {@code 501} means a
 * deployment mounted a route its resolver cannot serve, and a {@code 405} means something that is not this
 * project's client is talking to the port. Driving them through {@code VellumHessianClient} would test its error
 * handling; driving them over a raw request tests what the servlets answer, which is the claim.
 *
 * <p>The {@code 501}s are reachable because {@code EndpointResolver.fixed} hands the <em>same</em> object to every
 * mount while the routes dispatch four different interfaces. A plain {@link RepositoryEndpoint} therefore serves
 * {@code /rpc} and cannot serve {@code /rpc/projects} or {@code /checkout} — the misconfigured deployment,
 * staged exactly.
 */
class HessianRefusalStatusesTest {

    /** Serves the sync interface and nothing else, so the wider routes have an endpoint that cannot answer them. */
    private static final class SyncOnly implements RepositoryEndpoint {
        @Override
        public VersionId headOf(String projectId, String branch) {
            return VersionId.of("v1");
        }

        @Override
        public Version commit(String p, String b, VersionId base, ChangePackage cp, LogMessage log, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return List.of();
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
        }
    }

    private RequestCounters counters;
    private JettyHessianServer server;
    private URI base;

    @BeforeEach
    void start() {
        counters = new RequestCounters();
        server = new JettyHessianServer(EndpointResolver.fixed(new SyncOnly()),
                new EmbeddedServerPolicy(null, null, null, 0, counters), 0).start();
        base = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /** A route whose resolver cannot serve its interface answers 501 rather than failing inside the skeleton. */
    @Test
    void theRpcRouteRefusesASurfaceItsEndpointDoesNotServe() throws Exception {
        long errors = counters.errors();

        HttpResponse<String> refused = post(HessianPaths.RPC_PROJECTS_PATH);

        assertEquals(501, refused.statusCode(),
                "a mount whose resolver serves a different interface must say so, not fail while unmarshalling");
        assertEquals(1, counters.errors() - errors, "the 501 did not reach the node's error total");
    }

    /** ...and the same for the stream route, whose 501 says what it is that this endpoint does not serve. */
    @Test
    void theCheckoutRouteRefusesAnEndpointThatServesNoSnapshots() throws Exception {
        long errors = counters.errors();

        HttpResponse<String> refused = get(HessianPaths.CHECKOUT_PATH + "?project=lib");

        assertEquals(501, refused.statusCode(), "an endpoint that is no SnapshotSource cannot serve a checkout");
        assertEquals(1, counters.errors() - errors, "the 501 did not reach the node's error total");
    }

    /**
     * A checkout with no project is a bad request, and it is answered before the endpoint is resolved.
     *
     * <p>400 rather than 404: the caller sent a request that cannot be interpreted, which is a different thing
     * from asking after a project that is not there, and only one of the two is worth retrying.
     */
    @Test
    void aCheckoutWithoutAProjectIsABadRequest() throws Exception {
        long errors = counters.errors();

        HttpResponse<String> refused = get(HessianPaths.CHECKOUT_PATH);

        assertEquals(400, refused.statusCode(), "a checkout naming no project cannot be served or reported as 404");
        assertEquals(1, counters.errors() - errors, "the 400 did not reach the node's error total");
    }

    /**
     * A POST to the checkout route is refused as 405 — and counted, which it was not.
     *
     * <p>The paired assertion is the whole point. {@code HttpServlet} already answered this 405 correctly; what it
     * could not do was tell the node that a request had arrived, because the counting sat below the dispatch it
     * never reached.
     */
    @Test
    void aNonGetOnTheCheckoutRouteIsRefusedAndCounted() throws Exception {
        long requests = counters.requests();
        long errors = counters.errors();

        HttpResponse<String> refused = post(HessianPaths.CHECKOUT_PATH + "?project=lib");

        assertEquals(405, refused.statusCode(), "the checkout route streams a GET and refuses anything else");
        assertEquals(1, counters.requests() - requests,
                "a request arrived at the checkout route with the wrong method and the node's request total did "
                        + "not move, so the refusal is real and invisible");
        assertEquals(1, counters.errors() - errors, "...and it was not counted as an error either");
    }

    /** The RPC route's own 405, the symmetry the checkout route was missing. */
    @Test
    void aGetOnTheRpcRouteIsRefusedAndCounted() throws Exception {
        long requests = counters.requests();
        long errors = counters.errors();

        HttpResponse<String> refused = get(HessianPaths.RPC_PATH);

        assertEquals(405, refused.statusCode(), "the RPC route dispatches a POST and refuses anything else");
        assertEquals(1, counters.requests() - requests, "the refused GET is missing from the request total");
        assertEquals(1, counters.errors() - errors, "...and from the error total");
    }

    // ---- helpers ---------------------------------------------------------------

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(base.resolve(path)).GET());
    }

    private HttpResponse<String> post(String path) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(base.resolve(path))
                .POST(HttpRequest.BodyPublishers.ofString("")));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
