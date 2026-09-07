package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.EndpointResolver;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportHeaders;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The hybrid transport's streaming routes as Jakarta servlets, so the node's Hessian port can move a large
 * change package one bounded frame at a time instead of buffering it whole.
 *
 * <h2>What this closes</h2>
 * {@code docs/deployment.md} used to file {@code commit-stream} under "still JSON-only, and <em>not</em>
 * deliberately": the deployed Hessian dialect marshalled one buffered object graph per call, so a large commit
 * was held whole at both ends, and the reason first written for it — that this was a property of Hessian — was
 * wrong. {@link HybridRepositoryServer} had implemented exactly this framing since before that paragraph was
 * written; it simply ran on the JDK {@code com.sun.net.httpserver} and nothing mounted it. This is the same
 * protocol ({@link RepositoryStreamProtocol}, shared with that server rather than copied from it) on the host
 * the port actually runs.
 *
 * <h2>What adoption cost, which is the interesting part</h2>
 * Mounting it was three lines. Making it fit to mount was the work, because an unadopted island is not held to
 * the standards of the code around it and this one was not:
 *
 * <ul>
 *   <li><b>It never sent a credential.</b> {@code HybridRepositoryClient} set {@code Content-Type} and nothing
 *       else, so on a resolver-backed node every streamed call would have arrived unauthenticated. That is
 *       invisible in a test that serves a fixed endpoint, which is what both of its tests did.</li>
 *   <li><b>It had no edge controls.</b> No rate limit, no admission control, no body ceiling, no counters, no
 *       drain — {@link HybridRepositoryServer} binds its own socket and answers below all of them. Extending
 *       {@link PolicyGuardedServlet} is what makes those non-optional here.</li>
 *   <li><b>Its frames were unbounded.</b> A four-byte length prefix chosen by the peer, read and honoured. See
 *       {@code HessianFrames.DEFAULT_MAX_FRAME_BYTES}.</li>
 * </ul>
 *
 * <p>None of the three was a bug in the hybrid dialect as written. They are what "not adopted" meant.
 *
 * <h2>Compression, and why it is whole-stream</h2>
 * Both bulk directions are gzipped: the commit's request body and the change stream's response. <b>One gzip
 * member across the whole frame stream, never one per frame</b>, and that was measured rather than assumed —
 * per-frame compression is 4–6% <em>larger</em> than sending the frames uncompressed, at every payload size,
 * because an operation frame is around 150 bytes against gzip's ~20 bytes of header and trailer and because
 * nothing is shared between frames. Almost all of the win is the dictionary: whole-stream reaches 5% of the raw
 * bytes at 2,000 operations, where re-starting the deflater every 16 frames only reaches 12%.
 *
 * <p>Compressing the stream as one member does not cost the property the framing exists for. gzip's window is
 * 32 KiB whatever the payload, and frames are still read one at a time out of the inflated stream — so a commit
 * of any size is still bounded at both ends, which is the thing that would have justified per-frame and does not.
 */
public final class HessianStreamServlet extends PolicyGuardedServlet {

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
    private static final long serialVersionUID = -1233303827084178315L;

    /** Which of the two streaming calls this mount serves — a path is one call here, unlike the RPC routes. */
    public enum Route {
        /** {@code /commit-stream}: header frame, then one operation frame at a time, then one result frame. */
        COMMIT,
        /** {@code /changes-stream}: one query frame, then a status frame and one operation frame per change. */
        CHANGES
    }

    private final transient Route route;
    private final transient RepositoryStreamProtocol protocol;

    public HessianStreamServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy, Route route) {
        this(endpoints, policy, route, new RepositoryStreamProtocol());
    }

    public HessianStreamServlet(EndpointResolver endpoints, EmbeddedServerPolicy policy, Route route,
                                RepositoryStreamProtocol protocol) {
        super(endpoints, policy);
        this.route = route;
        this.protocol = protocol;
    }

    @Override
    protected void dispatch(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // The caller's credential, resolved exactly as the RPC route resolves it — same header, same resolver,
        // same 501 when a deployment mounts a route its resolver cannot serve. A streaming route is not a
        // second trust boundary; it is the same one, and it authenticates before it reads a frame.
        Object endpoint = endpoints.resolve(request.getHeader(TransportHeaders.SESSION));
        if (!(endpoint instanceof RepositoryEndpoint sync)) {
            policy.countError();
            response.sendError(HttpServletResponse.SC_NOT_IMPLEMENTED,
                    "this endpoint does not serve " + RepositoryEndpoint.class.getSimpleName());
            return;
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("x-application/hessian");
        // The reply is a frame stream of unknown length, so it is chunked and the status is committed before the
        // first frame. That is why an error past this point is a frame rather than a status — see the protocol.
        //
        // A change stream is compressed when the caller admits it; a commit's reply is one small frame and is
        // not. There is no size threshold here, unlike the JSON port's 512-byte one, and that is a measured
        // decision rather than an omission: this route is only reached at all when the payload is bulk, because
        // the client routes anything smaller to RPC. The threshold is the routing.
        boolean compress = route == Route.CHANGES
                && HttpCompression.accepts(request.getHeader("Accept-Encoding"));
        if (compress) {
            response.setHeader("Content-Encoding", HttpCompression.GZIP);
        }
        boolean ok;
        // The caller's context is already bound by PolicyGuardedServlet. A streamed commit is the longest call
        // this port serves and therefore the one most worth being able to find in a trace afterwards.
        try (InputStream in = capped(request);
             OutputStream out = compress
                     ? new GZIPOutputStream(response.getOutputStream())
                     : response.getOutputStream()) {
            ok = route == Route.COMMIT
                    ? protocol.commitStream(in, out, sync)
                    : protocol.changesStream(in, out, sync);
        }
        if (!ok) {
            // Counted here rather than inside the protocol, so the count belongs to the request and happens once
            // even though the protocol is driven by two hosts. The status is still 200: the failure is a frame,
            // as a fault on the RPC route is a fault inside a 200, and vellum_http_errors_total means "a request
            // that failed" rather than "a request answered with an error status".
            policy.countError();
        }
    }
}
