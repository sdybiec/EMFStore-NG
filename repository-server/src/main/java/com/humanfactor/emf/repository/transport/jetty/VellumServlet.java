package com.humanfactor.emf.repository.transport.jetty;

import com.humanfactor.emf.repository.transport.RequestHandler;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;

/**
 * A Jakarta servlet that adapts every request onto a provider-neutral {@link RequestHandler} through a
 * {@link JettyServerExchange} — so a JSON server's {@code handle(ServerExchange)} routing runs unchanged inside
 * a Jetty 12 container. One servlet serves any of the three servers ({@code RepositoryHttpServer::handle},
 * {@code AdminHttpServer::handle}, {@code EditViewHttpServer::handle}).
 */
public final class VellumServlet extends HttpServlet {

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
    private static final long serialVersionUID = -158274812091487698L;

    private final transient RequestHandler handler;

    public VellumServlet(RequestHandler handler) {
        this.handler = handler;
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        handler.handle(new JettyServerExchange(request, response));
    }
}
