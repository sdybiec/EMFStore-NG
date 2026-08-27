package com.humanfactor.emf.repository.transport.http.server;

import com.humanfactor.emf.repository.transport.ServerExchange;
import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;

/**
 * The {@link ServerExchange} binding over the JDK's {@code com.sun.net.httpserver.HttpExchange} — the
 * zero-dependency default provider. This class is the <b>only</b> place the request-handling code touches the
 * JDK HTTP API; the handlers themselves ({@code RepositoryHttpServer}) speak {@link ServerExchange}, so an
 * embedded-server binding (Jetty, ...) is a sibling adapter, not a fork of the routing logic.
 */
final class JdkServerExchange implements ServerExchange {

    private final HttpExchange ex;

    private volatile boolean detached; // true ⇒ a stream thread owns the response, so close() defers to it

    JdkServerExchange(HttpExchange ex) {
        this.ex = ex;
    }

    @Override
    public String method() {
        return ex.getRequestMethod();
    }

    @Override
    public String path() {
        return ex.getRequestURI().getPath();
    }

    @Override
    public String rawQuery() {
        return ex.getRequestURI().getRawQuery();
    }

    @Override
    public String requestHeader(String name) {
        return ex.getRequestHeaders().getFirst(name);
    }

    @Override
    public String remoteAddress() {
        InetSocketAddress remote = ex.getRemoteAddress();
        return remote == null || remote.getAddress() == null ? null : remote.getAddress().getHostAddress();
    }

    @Override
    public InputStream requestBody() {
        return ex.getRequestBody();
    }

    @Override
    public void setResponseHeader(String name, String value) {
        ex.getResponseHeaders().set(name, value);
    }

    @Override
    public OutputStream beginResponse(int status, long length) throws IOException {
        // JDK semantics: length > 0 ⇒ fixed Content-Length; length == 0 ⇒ chunked; length == -1 ⇒ no body.
        long jdkLength = length == CHUNKED ? 0 : (length == 0 ? -1 : length);
        ex.sendResponseHeaders(status, jdkLength);
        return ex.getResponseBody();
    }

    @Override
    public void close() {
        if (!detached) {
            ex.close();
        }
    }

    /**
     * A {@code com.sun.net.httpserver} exchange is not tied to the handler thread — the connection stays open
     * until the exchange is closed, whoever closes it — so detaching is simply declining to close it here.
     */
    @Override
    public Runnable detach() {
        detached = true;
        return ex::close;
    }
}
