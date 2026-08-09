package com.humanfactor.emf.repository.transport.hessian.server;

import com.humanfactor.emf.repository.api.RepositoryEndpoint;

import com.caucho.hessian.io.SerializerFactory;
import com.caucho.hessian.server.HessianSkeleton;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;

/**
 * The Jakarta ({@code jakarta.servlet}) Hessian RPC endpoint (spec §3.2) — the servlet-container form
 * of {@link HessianRpcServer}, for deployment behind Jetty 12 / any Servlet 6 container.
 *
 * <p>This is deliberately <em>not</em> a subclass of Caucho's {@code com.caucho.hessian.server.HessianServlet}:
 * that class {@code extends javax.servlet.http.HttpServlet} and instantiates its service object by class
 * name, neither of which suits a Jakarta container driven from a live {@link RepositoryEndpoint}. Instead
 * this wraps the servlet-namespace-agnostic {@link HessianSkeleton} — {@code invoke(InputStream,
 * OutputStream, SerializerFactory)} — so the very same RPC core that runs on the JDK
 * {@code com.sun.net.httpserver} ({@link HessianRpcServer}, {@link HybridRepositoryServer}) drops onto
 * {@code jakarta.servlet} unchanged. Raw domain objects are marshaled through
 * {@link HessianDomainSerializerFactory}, whose {@code SerializerFactory} carries the type-allowlist
 * guard, so a hostile peer can construct only the allowed repository types.
 *
 * @see JettyHessianServer the embedded Jetty 12 host that mounts this servlet
 */
public final class VellumHessianServlet extends HttpServlet {

    private final transient HessianSkeleton skeleton;
    private final transient SerializerFactory serializers;

    public VellumHessianServlet(RepositoryEndpoint endpoint) {
        this(endpoint, HessianDomainSerializerFactory.serializerFactory());
    }

    public VellumHessianServlet(RepositoryEndpoint endpoint, SerializerFactory serializers) {
        this.skeleton = new HessianSkeleton(endpoint, RepositoryEndpoint.class);
        this.serializers = serializers;
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED, "Hessian RPC requires POST");
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("x-application/hessian");
        try (InputStream in = request.getInputStream(); OutputStream out = response.getOutputStream()) {
            skeleton.invoke(in, out, serializers); // marshals the call onto the RepositoryEndpoint method
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Hessian servlet dispatch failed", e);
        }
    }
}
