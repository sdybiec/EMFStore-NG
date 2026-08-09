package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.BRANCH_PARAM;
import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.PROJECT_PARAM;
import static com.humanfactor.emf.repository.transport.hessian.SnapshotStreamProtocol.VERSION_PARAM;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.snapshot.SnapshotSource;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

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

    private final transient SnapshotSource source;

    public SnapshotStreamServlet(SnapshotSource source) {
        this.source = source;
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String projectId = request.getParameter(PROJECT_PARAM);
        if (projectId == null || projectId.isBlank()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "missing '" + PROJECT_PARAM + "' parameter");
            return;
        }
        String version = request.getParameter(VERSION_PARAM);
        String branch = request.getParameter(BRANCH_PARAM);

        CheckoutResult checkout;
        try {
            checkout = version != null && !version.isBlank()
                    ? source.checkoutVersion(projectId, VersionId.of(version))
                    : source.checkout(projectId, branch == null || branch.isBlank() ? Branch.DEFAULT : branch);
        } catch (RuntimeException resolveFailure) {
            // No such project / branch / version — fail before streaming so the client sees a clean error.
            response.sendError(HttpServletResponse.SC_NOT_FOUND, resolveFailure.getMessage());
            return;
        }

        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/x-ndjson; charset=utf-8");
        Project project = checkout.project();
        try (OutputStream os = response.getOutputStream()) {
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
