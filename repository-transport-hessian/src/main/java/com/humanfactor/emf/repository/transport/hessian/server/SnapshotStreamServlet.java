package com.humanfactor.emf.repository.transport.hessian.server;

import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.BRANCH_PARAM;
import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.PROJECT_PARAM;
import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.VERSION_PARAM;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import java.util.zip.GZIPOutputStream;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;
import com.humanfactor.emf.repository.logging.CorrelationContext;
import com.humanfactor.emf.repository.tracing.TraceContext;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Streaming checkout for the Jetty / Hessian deployment (spec §3.2): a Jakarta servlet that hands a
 * fresh client the full project snapshot as <b>NDJSON</b> — one header line ({@code version},
 * {@code branch}), then one model element per line — written straight to the response stream, so a
 * large model (the whole Gutenberg library, say) is never buffered as one body. It is the streaming
 * counterpart to {@link VellumHessianServlet}: that servlet carries the small, chatty
 * {@code RepositoryEndpoint} sync calls over Hessian RPC, this one carries the one bulk transfer —
 * bootstrapping the baseline — over a streaming GET, so a client no longer needs a local copy of the
 * model to start from. The same NDJSON element wire ({@link WireCodec#encodeElement}) as the JDK
 * {@code RepositoryHttpServer} checkout stream, read back by {@link com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient SnapshotStreamClient}.
 *
 * <p>The checkout is resolved <em>before</em> any bytes are written, so a bad project / branch / version
 * maps to a clean {@code 404} instead of a truncated stream.
 *
 * @see JettyHessianServer the embedded Jetty 12 host that mounts this alongside the RPC servlet
 */
public final class SnapshotStreamServlet extends HttpServlet {

    /** Credential → the snapshot surface it earns, or null when the resolved endpoint serves no snapshots. */
    private final transient Function<String, SnapshotSource> sources;
    private final transient EmbeddedServerPolicy policy;

    /**
     * Streams the snapshot the caller's {@code X-Session-Id} entitles them to — the guarded form. A whole
     * project snapshot is the largest thing this node will hand out in one response, so this route needs the
     * same READ check the RPC one does; it does not get it for free from being a different servlet.
     */
    public SnapshotStreamServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy) {
        this.sources = credential ->
                endpoints.resolve(credential) instanceof SnapshotSource snapshots ? snapshots : null;
        this.policy = policy;
    }

    /** Serves one source to every caller, unauthenticated and unmetered — see {@link EndpointResolver#fixed}. */
    public SnapshotStreamServlet(SnapshotSource source) {
        this.sources = credential -> source;
        this.policy = EmbeddedServerPolicy.none();
    }

    /**
     * Counted and method-checked here rather than in {@link #doGet}, because a request that arrives with the wrong
     * method is still a request that arrived. Left below the dispatch, a {@code POST} to this route reached
     * {@code HttpServlet}'s own {@code 405} and appeared in no counter at all — while the RPC route counted the
     * identical refusal as both a request and an error. An asymmetry in the direction of under-reporting, which is
     * the failure the counters exist to prevent.
     */
    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        policy.countRequest();
        if (!"GET".equalsIgnoreCase(request.getMethod())) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "checkout streaming requires GET");
            return;
        }
        super.service(request, response); // → doGet
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        try (CorrelationContext.Scope correlation =
                     CorrelationContext.begin(request.getHeader(CorrelationContext.HEADER));
             TraceContext.Scope trace = TraceContext.begin(request.getHeader(TraceContext.HEADER))) {
            stream(request, response);
        }
    }

    private void stream(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // Metered before any work: a checkout is the largest thing this port will serve, so it is the last route
        // that should be exempt from the limit the RPC route observes.
        if (!policy.admits(RateLimitKey.of(request))) {
            policy.countRateLimited();
            response.setHeader("Retry-After", String.valueOf(policy.retryAfterSeconds()));
            response.sendError(429, "rate limit exceeded");
            return;
        }
        // Admission control, as on the RPC route: the limiter refuses a caller asking too often, this refuses
        // everybody when the node is at its ceiling. A checkout holds a slot for as long as it streams, which is
        // the point — a whole-project snapshot is the most expensive thing this port serves.
        if (!policy.admitInFlight()) {
            policy.countError();
            response.setHeader("Retry-After", "1");
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "server overloaded; retry");
            return;
        }
        try {
            serve(request, response);
        } finally {
            policy.releaseSlot(); // the slot is held for the whole stream, so it must be freed on every exit
        }
    }

    private void serve(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String projectId = request.getParameter(PROJECT_PARAM);
        if (projectId == null || projectId.isBlank()) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "missing '" + PROJECT_PARAM + "' parameter");
            return;
        }
        String version = request.getParameter(VERSION_PARAM);
        String branch = request.getParameter(BRANCH_PARAM);

        SnapshotSource source = sources.apply(request.getHeader(TransportHeaders.SESSION));
        if (source == null) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_NOT_IMPLEMENTED,
                    "this endpoint does not serve whole-project snapshots");
            return;
        }

        CheckoutResult checkout;
        try {
            checkout = version != null && !version.isBlank()
                    ? source.checkoutVersion(projectId, VersionId.of(version))
                    : source.checkout(projectId, branch == null || branch.isBlank() ? Branch.DEFAULT : branch);
        } catch (AuthenticationException unauthenticated) {
            // Before the catch-all below, because "you are not logged in" and "there is no such project" are
            // different answers and a client can act on only one of them. Folding them into 404 would send a
            // client with an expired session hunting for a project that is sitting right there.
            policy.countError();
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, unauthenticated.getMessage());
            return;
        } catch (AccessDeniedException denied) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_FORBIDDEN, denied.getMessage());
            return;
        } catch (RuntimeException resolveFailure) {
            // No such project / branch / version — fail before streaming so the client sees a clean error.
            policy.countError();
            response.sendError(HttpServletResponse.SC_NOT_FOUND, resolveFailure.getMessage());
            return;
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-ndjson; charset=utf-8");
        // Compressed for any caller that admits it, with no size threshold — the two reasons the JSON port's
        // own checkout stream has none either. The length is not known in advance, since the whole point is not
        // to build the snapshot as one body; and this is the single largest response the node serves, measured
        // at 80,294 bytes for a 500-element project against 2,893 gzipped. There is no size at which skipping
        // it wins.
        //
        // It stays streamed. gzip is a stream format, so the snapshot is deflated a line at a time and the
        // response stays chunked with no Content-Length — the element loop below is unchanged, which is the
        // property that matters: a whole-Gutenberg checkout is still never held as one body.
        boolean gzip = HttpCompression.accepts(request.getHeader("Accept-Encoding"));
        if (gzip) {
            response.setHeader("Content-Encoding", HttpCompression.GZIP);
        }
        Project project = checkout.project();
        try (OutputStream os = gzip
                ? new GZIPOutputStream(response.getOutputStream())
                : response.getOutputStream()) {
            writeLine(os, Json.obj("version", checkout.version().value(),
                    "branch", checkout.branch() == null ? "" : checkout.branch()));
            for (ModelElementId id : project.elementIds()) {
                writeLine(os, WireCodec.encodeElement(project.element(id)));
            }
        }
    }

    private static void writeLine(OutputStream os, Object json) throws IOException {
        os.write((Json.write(json) + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
