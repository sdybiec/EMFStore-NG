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
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.TransportHeaders;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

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
public final class SnapshotStreamServlet extends PolicyGuardedServlet {

    /**
     * Pinned to the value the JVM had been computing, so declaring an identity here changes nothing.
     *
     * <p>Serializable only by inheritance: {@code jakarta.servlet.http.HttpServlet} implements it, so every servlet
     * does. Nothing serializes this one — a container persists sessions, not servlet instances — so it carries the
     * fragility of an undeclared identity without the exposure. Pinned for the same reason the rest of the tree is:
     * an identity computed from the class's own member signatures makes "add a method" a question about where
     * instances might have been written, and pinning removes the question instead of re-answering it.
     *
     * <p>Found by the reflective sweep rather than the source one, which had walked the type graph from the JDK's
     * serializable bases and did not know {@code HttpServlet} was one.
     */
    private static final long serialVersionUID = 2137334469550174496L;

    /** Credential → the snapshot surface it earns, or null when the resolved endpoint serves no snapshots. */
    private final transient Function<String, SnapshotSource> sources;

    /**
     * Streams the snapshot the caller's {@code X-Session-Id} entitles them to — the guarded form. A whole
     * project snapshot is the largest thing this node will hand out in one response, so this route needs the
     * same READ check the RPC one does; it does not get it for free from being a different servlet.
     */
    public SnapshotStreamServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy) {
        super(endpoints, policy, "GET");
        this.sources = credential ->
                endpoints.resolve(credential) instanceof SnapshotSource snapshots ? snapshots : null;
    }

    /**
     * Serves one source to every caller, unauthenticated and unmetered — see {@link EndpointResolver#fixed}.
     *
     * <p>The resolver handed up is a refusal rather than {@code EndpointResolver.fixed(source)}, because a
     * {@link SnapshotSource} is not a {@code RepositoryEndpoint} and this route does not read
     * {@link #endpoints} at all — it resolves through {@link #sources}. Passing something that resolves to
     * nothing says that plainly; passing null would leave a field the base is entitled to use holding a
     * surprise for whoever next reaches for it.
     */
    public SnapshotStreamServlet(SnapshotSource source) {
        super(credential -> null, EmbeddedServerPolicy.none(), "GET");
        this.sources = credential -> source;
    }

    @Override
    protected void dispatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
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
            // elementForReading: the claim above is about the RESPONSE body, and element() would break it on the
            // other side — a lazy checkout promotes every element it is asked for, so streaming one would make it
            // resident to send it. Nothing here edits.
            for (ModelElementId id : project.elementIds()) {
                writeLine(os, WireCodec.encodeElement(project.elementForReading(id)));
            }
        }
    }

    private static void writeLine(OutputStream os, Object json) throws IOException {
        os.write((Json.write(json) + "\n").getBytes(StandardCharsets.UTF_8));
    }
}
