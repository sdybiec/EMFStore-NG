package com.humanfactor.emf.repository.transport.hessian.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;

/**
 * Pins a <b>cleartext</b> request to HTTP/1.1, because the h2c upgrade and this server do not survive each other.
 *
 * <h2>The mechanism, which was diagnosed on the streaming routes first</h2>
 * The JDK's {@code HttpClient} defaults to HTTP/2, and over cleartext that means it offers {@code Upgrade: h2c} on
 * the first request of a connection. Jetty answers {@code 101} and then reads what follows as an HTTP/2 connection
 * preface — it fails in {@code PrefaceParser} and resets the stream, and the client reports a bare
 * "RST_STREAM: Stream cancelled" with nothing in it naming the cause. The mirror of the same confusion has been seen
 * from the other side, with the client decoding the server's bytes as HTTP/2 frames and failing in the JDK's
 * {@code FramesDecoder} with a frame type and length that are really just the response's own bytes.
 *
 * <p>It is <b>order-dependent</b>, which is what makes it worth pinning rather than tolerating: the upgrade happens
 * only on the FIRST request over a connection, so a route succeeds or fails depending on what ran before it and
 * whether that upgraded the connection first. A defect that depends on call order is one that passes in isolation
 * and fails in a suite, which is the shape that wastes the most time per occurrence.
 *
 * <p>Over TLS none of this applies — ALPN negotiates {@code h2} during the handshake, with no upgrade and no preface
 * to misread — so an {@code https} client keeps HTTP/2 and its multiplexing. That is the deployment configuration;
 * this exists for a loopback or behind-a-proxy one, where losing multiplexing costs nothing worth having.
 *
 * <h2>Why this is a shared helper and not a line in each client</h2>
 * It was a line in one client. {@code HybridRepositoryClient} pinned two of its routes and carried the whole
 * explanation in a comment there, and the reasoning stayed local while the hazard did not: the checkout stream in
 * {@link SnapshotStreamClient} — the largest response the node serves — and the RPC calls in
 * {@link RemoteRepositoryService} went on offering h2c on cleartext. A remedy that has to be remembered separately
 * at every call site is one that will be missed at the next one.
 */
final class CleartextHttpVersion {

    private CleartextHttpVersion() {
    }

    /**
     * Pins {@code builder} to HTTP/1.1 when {@code uri} is cleartext, and leaves it alone when it is {@code https}.
     *
     * @return the same builder, so it can be used inline in a chain
     */
    static HttpRequest.Builder pin(HttpRequest.Builder builder, URI uri) {
        if (uri != null && !"https".equalsIgnoreCase(uri.getScheme())) {
            builder.version(HttpClient.Version.HTTP_1_1);
        }
        return builder;
    }
}
