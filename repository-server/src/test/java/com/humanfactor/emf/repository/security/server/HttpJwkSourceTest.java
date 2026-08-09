package com.humanfactor.emf.repository.security.server;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.Signature;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The production JWKS binding ({@link HttpJwkSource}) against a real (loopback) HTTP endpoint: it fetches and
 * decodes an RSA key so signatures verify, caches within its TTL, refetches once for an unknown {@code kid}
 * (rotation) while rate-limiting that retry, and surfaces a transport error rather than an empty key set.
 */
class HttpJwkSourceTest {

    private static final long TTL = 300_000;
    private static final long MIN_REFETCH = 10_000;

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** Starts a loopback server that returns {@code body.get()} for GET /jwks, counting hits. */
    private URI serveJwks(AtomicReference<String> body, AtomicInteger hits) throws Exception {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/jwks", exchange -> {
            hits.incrementAndGet();
            byte[] bytes = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        return URI.create("http://localhost:" + server.getAddress().getPort() + "/jwks");
    }

    @Test
    void fetchesAKeyThatVerifiesARealSignature() throws Exception {
        KeyPair keyPair = TestJwts.rsaKeyPair();
        URI uri = serveJwks(new AtomicReference<>(TestJwts.jwksJson("k1", keyPair)), new AtomicInteger());
        HttpJwkSource source = new HttpJwkSource(uri, HttpClient.newHttpClient(), TTL, MIN_REFETCH, () -> 0L);

        PublicKey key = source.findKey("k1");
        assertNotNull(key);

        byte[] message = "hello".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(keyPair.getPrivate());
        signer.update(message);
        byte[] signature = signer.sign();

        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(message);
        assertTrue(verifier.verify(signature), "the fetched key verifies a signature from its private half");
    }

    @Test
    void fetchesAnEcKeyThatVerifiesAnEs256Signature() throws Exception {
        KeyPair keyPair = TestJwts.ecKeyPair("P-256");
        URI uri = serveJwks(new AtomicReference<>(TestJwts.ecJwksJson("ec1", "P-256", keyPair)), new AtomicInteger());
        HttpJwkSource source = new HttpJwkSource(uri, HttpClient.newHttpClient(), TTL, MIN_REFETCH, () -> 0L);

        PublicKey key = source.findKey("ec1");
        assertNotNull(key);

        byte[] message = "hello".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(keyPair.getPrivate());
        signer.update(message);
        byte[] signature = signer.sign();

        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(key);
        verifier.update(message);
        assertTrue(verifier.verify(signature), "the fetched EC key verifies a P1363 ECDSA signature");
    }

    @Test
    void fetchesAnOkpKeyThatVerifiesAnEdDsaSignature() throws Exception {
        KeyPair keyPair = TestJwts.ed25519KeyPair();
        URI uri = serveJwks(new AtomicReference<>(TestJwts.okpJwksJson("ed1", keyPair)), new AtomicInteger());
        HttpJwkSource source = new HttpJwkSource(uri, HttpClient.newHttpClient(), TTL, MIN_REFETCH, () -> 0L);

        PublicKey key = source.findKey("ed1");
        assertNotNull(key);

        byte[] message = "hello".getBytes(StandardCharsets.UTF_8);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(message);
        byte[] signature = signer.sign();

        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update(message);
        assertTrue(verifier.verify(signature), "the fetched OKP key verifies an Ed25519 signature");
    }

    @Test
    void cachesWithinTheTtlAndRefetchesAfterItExpires() throws Exception {
        KeyPair keyPair = TestJwts.rsaKeyPair();
        AtomicInteger hits = new AtomicInteger();
        URI uri = serveJwks(new AtomicReference<>(TestJwts.jwksJson("k1", keyPair)), hits);
        AtomicLong clock = new AtomicLong(0);
        HttpJwkSource source = new HttpJwkSource(uri, HttpClient.newHttpClient(), TTL, MIN_REFETCH, clock::get);

        assertNotNull(source.findKey("k1"));
        assertNotNull(source.findKey("k1"));
        assertEquals(1, hits.get(), "a second lookup within the TTL is served from cache");

        clock.addAndGet(TTL + 1);
        assertNotNull(source.findKey("k1"));
        assertEquals(2, hits.get(), "the key set is refetched once the TTL lapses");
    }

    @Test
    void refetchesOnceForARotatedKeyThenRateLimitsTheRetry() throws Exception {
        KeyPair first = TestJwts.rsaKeyPair();
        AtomicInteger hits = new AtomicInteger();
        AtomicReference<String> body = new AtomicReference<>(TestJwts.jwksJson("k1", first));
        URI uri = serveJwks(body, hits);
        AtomicLong clock = new AtomicLong(0);
        HttpJwkSource source = new HttpJwkSource(uri, HttpClient.newHttpClient(), TTL, MIN_REFETCH, clock::get);

        assertNotNull(source.findKey("k1"));      // cold fetch → hits = 1
        assertEquals(1, hits.get());

        // The IdP rotates in k2; advance past the coalescing window so the unknown-kid lookup may refetch.
        KeyPair second = TestJwts.rsaKeyPair();
        body.set(TestJwts.jwksJson("k2", second));
        clock.addAndGet(MIN_REFETCH + 1);
        assertNotNull(source.findKey("k2"), "an unknown kid forces a refresh that picks up the rotated key");
        assertEquals(2, hits.get());

        // A second unknown-kid lookup immediately after is rate-limited — no fetch storm.
        assertNull(source.findKey("nope"));
        assertEquals(2, hits.get(), "the forced refresh is coalesced within the minimum refetch interval");
    }

    @Test
    void aTransportErrorSurfacesRatherThanAnEmptyKeySet() {
        // Nothing is listening on this port → the fetch fails; the source must not pretend the key set is empty.
        HttpJwkSource source = new HttpJwkSource(
                URI.create("http://localhost:1/jwks"), HttpClient.newHttpClient(), TTL, MIN_REFETCH, () -> 0L);
        assertThrows(IllegalStateException.class, () -> source.findKey("k1"));
    }
}
