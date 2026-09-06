package com.humanfactor.emf.repository.transport.hessian.client;

import com.caucho.hessian.client.HessianConnection;
import com.caucho.hessian.client.HessianConnectionException;
import com.caucho.hessian.client.HessianConnectionFactory;
import com.caucho.hessian.client.HessianProxyFactory;

import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.TransportHeaders;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Routes {@link HessianProxyFactory} RPC over a {@link java.net.http.HttpClient} instead of Hessian's
 * default {@code URLConnection} stack. This is what lets the RPC path share the transport's TLS (and
 * timeout / HTTP-2) configuration: hand it an {@code HttpClient} built with an {@code SSLContext} and
 * every Hessian call rides that TLS, exactly like the streaming path.
 *
 * <p>Hessian's {@link HessianConnection} is request-then-response ({@code getOutputStream} →
 * {@code sendRequest} → {@code getInputStream}); {@code HttpClient} is one-shot, so the request body
 * is buffered and dispatched on {@code sendRequest}.
 */
final class JavaNetHessianConnectionFactory implements HessianConnectionFactory {

    /** Headers java.net.http forbids callers from setting; Hessian occasionally offers them. */
    private static final Set<String> RESTRICTED = Set.of(
            "connection", "content-length", "date", "expect", "from", "host", "upgrade", "via", "warning");

    private final HttpClient http;

    /**
     * Headers added to every request on top of the ones Hessian itself offers — how the caller's
     * {@code X-Session-Id} reaches a guarded RPC port. Mutable and volatile because a client's session changes
     * over its life (login, re-login after expiry) while the Hessian proxy built around it does not.
     */
    private volatile Map<String, String> extraHeaders = Map.of();

    JavaNetHessianConnectionFactory(HttpClient http) {
        this.http = http;
    }

    void headers(Map<String, String> headers) {
        this.extraHeaders = Map.copyOf(headers);
    }

    @Override
    public void setHessianProxyFactory(HessianProxyFactory factory) {
        // no shared state needed
    }

    @Override
    public HessianConnection open(URL url) throws IOException {
        try {
            return new Connection(http, url.toURI(), extraHeaders);
        } catch (URISyntaxException e) {
            throw new IOException("bad Hessian URL " + url, e);
        }
    }

    private static final class Connection implements HessianConnection {

        private final HttpClient http;
        private final URI uri;
        private final ByteArrayOutputStream requestBody = new ByteArrayOutputStream();
        private final Map<String, String> headers = new LinkedHashMap<>();
        private HttpResponse<byte[]> response;
        /** The reply as the decoder should see it: inflated when the server gzipped it. */
        private byte[] body;

        Connection(HttpClient http, URI uri, Map<String, String> extraHeaders) {
            this.http = http;
            this.uri = uri;
            // Seeded first so Hessian's own addHeader calls win a collision — the transport owns Content-Type.
            this.headers.putAll(extraHeaders);
        }

        @Override
        public void addHeader(String name, String value) {
            headers.put(name, value);
        }

        @Override
        public OutputStream getOutputStream() {
            return requestBody;
        }

        @Override
        public void sendRequest() throws IOException {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(requestBody.toByteArray()))
                    // Both halves are ours: java.net.http neither offers gzip nor decodes it, so asking without
                    // the inflate below would hand the Hessian decoder compressed bytes and produce its famous
                    // "unknown code" complaint about the first byte.
                    .header("Accept-Encoding", HttpCompression.GZIP);
            // The REQUEST body is deliberately not compressed, and the reason is a property of HTTP rather than
            // of this codec. Accept-Encoding negotiates the response; there is no header by which a client
            // learns, before sending, whether a server can decode a compressed request — so compressing one is
            // unilateral, and it fails against any server that cannot.
            //
            // On the JSON port that is safe, because its server is always ours. This port's is not: a documented
            // deployment mounts Caucho's own HessianServlet through a transformed jar (TransformedHessianServer),
            // and it will never inflate. Trying it produced exactly the failure that shape produces — "0x1f is
            // an unknown Hessian message code", the gzip magic byte reaching the decoder and being reported as a
            // codec fault rather than a missing feature one layer up. The framed routes have no such problem and
            // do compress their uploads: Caucho's servlet does not serve them at all.
            //
            // Our own hosts still inflate a compressed request if one arrives, so a client that knows what it is
            // talking to may do this; the default cannot assume it.
            // Read from this thread now, not when the client was built: the correlation id and trace change per
            // call, and the server binds its request context from them.
            TransportHeaders.stampContext(builder::header);
            headers.forEach((name, value) -> {
                if (!RESTRICTED.contains(name.toLowerCase())) {
                    try {
                        builder.header(name, value);
                    } catch (IllegalArgumentException ignored) {
                        // java.net.http rejected the header; skip it
                    }
                }
            });
            try {
                response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted sending Hessian request to " + uri, e);
            }
            // A non-200 body is not a Hessian reply, and handing it to the decoder anyway is how every
            // HTTP-level answer on this route used to reach the caller as "'<' is an unknown code" -- the
            // decoder's complaint about the first byte of an HTML error page. A throttled client was told its
            // payload was corrupt; so was one that had been refused, or had hit the wrong path. Hessian's own
            // HessianConnection contract is that sendRequest signals the failure, which its URLConnection
            // factory does and this one did not, so the status is reported here instead.
            int status = response.statusCode();
            if (status != 200) {
                throw new HessianConnectionException(
                        "HTTP " + status + " from " + uri + excerpt(response.body()));
            }
            // Inflated once, here, rather than in getInputStream(): getContentEncoding() is part of the
            // HessianConnection contract and Caucho's proxy consults it, so leaving the header visible while
            // handing over decoded bytes invites a second decode of an already-plain body.
            String encoding = response.headers().firstValue("content-encoding").orElse(null);
            if (HttpCompression.isGzipped(encoding)) {
                try (InputStream inflating = HttpCompression.inflate(
                        new ByteArrayInputStream(response.body()), encoding)) {
                    body = inflating.readAllBytes();
                }
            } else {
                body = response.body();
            }
        }

        /** A short, single-line glimpse of an error body — enough to identify it, never enough to spam a log. */
        private static String excerpt(byte[] body) {
            if (body == null || body.length == 0) {
                return "";
            }
            String text = new String(body, 0, Math.min(body.length, 200), StandardCharsets.UTF_8)
                    .replaceAll("\\s+", " ").trim();
            return text.isEmpty() ? "" : ": " + text;
        }

        @Override
        public int getStatusCode() {
            return response.statusCode();
        }

        @Override
        public String getStatusMessage() {
            return "HTTP " + response.statusCode();
        }

        /**
         * Always null, because {@link #getInputStream()} hands back bytes that are already decoded.
         *
         * <p>Reporting the wire's encoding here would be accurate about the socket and wrong about the stream
         * this connection actually exposes, which is the only thing the caller uses it for.
         */
        @Override
        public String getContentEncoding() {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(body);
        }

        @Override
        public void close() {
        }

        @Override
        public void destroy() {
        }
    }
}
