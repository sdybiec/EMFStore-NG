package com.humanfactor.emf.repository.transport.jetty;

import com.humanfactor.emf.repository.transport.ServerExchange;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * The {@link ServerExchange} binding over the Jakarta Servlet API (Servlet 6 / {@code jakarta.servlet}), so an
 * embedded Jetty 12 container serves the identical request handler the JDK {@code com.sun.net.httpserver}
 * default does — the production HTTP provider behind the same seam. This class is the only place the JSON
 * request path touches the servlet API; the routing/streaming/error logic in the servers is unchanged.
 */
final class JettyServerExchange implements ServerExchange {

    private final HttpServletRequest request;
    private final HttpServletResponse response;

    JettyServerExchange(HttpServletRequest request, HttpServletResponse response) {
        this.request = request;
        this.response = response;
    }

    @Override
    public String method() {
        return request.getMethod();
    }

    @Override
    public String path() {
        return request.getRequestURI(); // root context + "/*" mapping ⇒ the request path (query excluded)
    }

    @Override
    public String rawQuery() {
        return request.getQueryString();
    }

    @Override
    public String requestHeader(String name) {
        return request.getHeader(name);
    }

    @Override
    public String remoteAddress() {
        return request.getRemoteAddr();
    }

    @Override
    public InputStream requestBody() {
        try {
            return request.getInputStream();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public void setResponseHeader(String name, String value) {
        response.setHeader(name, value);
    }

    @Override
    public OutputStream beginResponse(int status, long length) throws IOException {
        response.setStatus(status);
        if (length >= 0) {
            response.setContentLengthLong(length); // exact length; length < 0 (CHUNKED) leaves it unset ⇒ streamed
        }
        return response.getOutputStream();
    }

    @Override
    public void close() {
        // The servlet container commits and closes the response once service() returns; nothing to release here.
        // When detached, the async context is what completes it — see detach().
    }

    /**
     * A servlet container completes the response when {@code service()} returns, so a held-open stream must start
     * an async context first. The timeout is cleared: a version-event stream is idle by design between commits,
     * and the container must not time it out.
     */
    @Override
    public Runnable detach() {
        jakarta.servlet.AsyncContext async = request.startAsync();
        async.setTimeout(0);
        return async::complete;
    }
}
