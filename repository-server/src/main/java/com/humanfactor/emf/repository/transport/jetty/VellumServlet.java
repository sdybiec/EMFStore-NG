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

    private final transient RequestHandler handler;

    public VellumServlet(RequestHandler handler) {
        this.handler = handler;
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
        handler.handle(new JettyServerExchange(request, response));
    }
}
