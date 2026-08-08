package com.humanfactor.emf.repository.transport;

import java.io.IOException;

/**
 * A provider-neutral HTTP request handler (production-readiness PROD-13): consumes one {@link ServerExchange}
 * and writes its response. The three JSON servers expose their routing as one of these
 * ({@code RepositoryHttpServer::handle}, {@code AdminHttpServer::handle}, {@code EditViewHttpServer::handle}),
 * so any HTTP provider binding — the JDK default or an embedded Jetty server — drives them through this single
 * seam.
 */
@FunctionalInterface
public interface RequestHandler {

    /** Routes and serves one request/response. */
    void handle(ServerExchange exchange) throws IOException;
}
