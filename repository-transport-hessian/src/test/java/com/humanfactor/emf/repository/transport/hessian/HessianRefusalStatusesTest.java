package com.humanfactor.emf.repository.transport.hessian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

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

import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;
import com.humanfactor.emf.repository.transport.hessian.server.VellumHessianServlet;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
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

    /**
     * A request body past the port's ceiling is refused with {@code 413}, before it is decoded.
     *
     * <p>The ceiling exists because of where an RPC skeleton does its work: it deserialises the <b>entire</b>
     * argument graph before it invokes anything, so a call taking a large {@code byte[]} — {@code importHistory},
     * {@code uploadMetamodel} — is already materialised in server heap by the time any guarded method could look
     * at it. A check inside the endpoint would be a check after the damage. The cap therefore lives on the
     * request stream, where it refuses <em>while</em> the body is being read, which is exactly how the JSON port
     * caps a blob upload.
     *
     * <p>Driven as a raw oversized POST rather than through a client, because what is being tested is the
     * transport refusing to decode — the bytes need not be a valid Hessian call, and it is better that they are
     * not: a body that is refused before parsing is the claim.
     */
    @Test
    void aRequestBodyOverTheCeilingIsRefusedBeforeItIsDecoded() throws Exception {
        RequestCounters counters = new RequestCounters();
        Server jetty = new Server();
        ServerConnector connector = new ServerConnector(jetty);
        connector.setPort(0);
        jetty.addConnector(connector);
        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(new VellumHessianServlet(EndpointResolver.fixed(new SyncOnly()),
                new EmbeddedServerPolicy(null, null, null, 0, counters, 1024), RepositoryEndpoint.class,
                HessianDomainSerializerFactory.serializerFactory()), HessianPaths.RPC_PATH);
        jetty.setHandler(context);
        jetty.start();
        try {
            URI rpc = URI.create("http://localhost:" + connector.getLocalPort() + HessianPaths.RPC_PATH);
            HttpResponse<String> refused = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(rpc)
                            .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[8192]))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            assertEquals(413, refused.statusCode(),
                    "a body eight times the ceiling must be refused as too large, not decoded");
            assertEquals(1, counters.errors(), "the refusal is a request that failed and must be counted");
        } finally {
            jetty.stop();
        }
    }

    /**
     * ...and an ordinary body is not refused, which is what makes the case above about the ceiling.
     *
     * <p>The control §2.2 asks for. A cap that refused every request would satisfy the {@code 413} assertion
     * perfectly and be an outage. This posts the same shape of request against the port's default ceiling and
     * asserts only that the answer is <em>not</em> {@code 413} — what the skeleton then makes of the bytes is
     * another test's business.
     */
    @Test
    void anOrdinaryBodyIsNotRefusedByTheCeiling() throws Exception {
        HttpResponse<String> served = post(HessianPaths.RPC_PATH, new byte[8192]);

        assertNotEquals(413, served.statusCode(),
                "the default 256 MiB ceiling refused an 8 KiB body, so the cap is not a cap but a closed port");
    }

    // ---- helpers ---------------------------------------------------------------

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(base.resolve(path)).GET());
    }

    private HttpResponse<String> post(String path) throws IOException, InterruptedException {
        return post(path, new byte[0]);
    }

    private HttpResponse<String> post(String path, byte[] body) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(base.resolve(path))
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)));
    }

    private static HttpResponse<String> send(HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return HttpClient.newHttpClient().send(request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
