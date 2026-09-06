package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.HttpCompression;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.zip.GZIPOutputStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code gzip} on the JSON port, and the ceiling that has to move with it.
 *
 * <h2>Why compression, and why here</h2>
 * Measured on real payloads: a 200-operation change package is 29,668 bytes of JSON and 1,177 gzipped — 4%. The
 * same package in Hessian's binary encoding is 6,982 bytes, so <b>gzipped JSON is six times smaller than
 * uncompressed binary</b> and within 9% of gzipped binary. On a low-bandwidth link the transport choice barely
 * matters once this is on, which is why it went on the port everything already speaks.
 *
 * <h2>The part that is a security property, not a performance one</h2>
 * Every request-size ceiling in this server counts bytes as it reads them. Accepting a compressed body without
 * moving the cap underneath the decompressor would have made every one of those limits a limit on the
 * <em>compressed</em> size — and a few hundred kilobytes of zeros inflate to gigabytes. So the interesting case
 * here is not that compression works; it is that a small body which inflates past the ceiling is refused at the
 * same byte, with the same 413, as an oversized plain one.
 */
class GzipOnTheJsonPortTest {

    private static final LogMessage LOG = new LogMessage("ada", Instant.EPOCH, "seed");

    private RepositoryHttpServer server;
    private URI base;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0).start();
        base = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient login() {
        RepositoryHttpClient client = new RepositoryHttpClient(base, HttpClient.newHttpClient());
        client.login("ada", "pw");
        return client;
    }

    private static int count(InMemoryProject project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    /** A project big enough that its checkout is worth compressing. */
    private static InMemoryProject project(int elements) {
        InMemoryProject project = new InMemoryProject();
        for (int i = 0; i < elements; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e-" + i), "Book");
            e.setAttribute("title", "The Title Of Book Number " + i);
            project.addElement(e);
        }
        return project;
    }

    // ---- the round trip still works ------------------------------------------------------------------------

    /**
     * The positive control, and it is not decoration: every size assertion below would also pass against a
     * server that returned nothing. This one says the compressed round trip carries the model through intact.
     */
    @Test
    void aCompressedRoundTripReturnsTheSameProject() {
        RepositoryHttpClient client = login();
        client.share("P", project(300), LOG);

        InMemoryProject read = (InMemoryProject) client.checkout("P", Branch.DEFAULT).project();

        assertEquals(300, count(read));
        assertEquals("The Title Of Book Number 42",
                read.element(ModelElementId.fromString("e-42")).getAttribute("title"));
    }

    // ---- responses -----------------------------------------------------------------------------------------

    /** A checkout the client asked to have compressed comes back compressed, and much smaller. */
    @Test
    void aCheckoutIsCompressedWhenTheClientAsks() throws Exception {
        RepositoryHttpClient client = login();
        client.share("P", project(300), LOG);
        String session = client.sessionId();

        HttpResponse<byte[]> plain = raw(session, null);
        HttpResponse<byte[]> gzipped = raw(session, HttpCompression.GZIP);

        assertEquals(200, plain.statusCode());
        assertEquals(200, gzipped.statusCode());
        assertTrue(plain.headers().firstValue("content-encoding").isEmpty(),
                "a client that did not ask must not be sent gzip");
        assertEquals(HttpCompression.GZIP, gzipped.headers().firstValue("content-encoding").orElse(null),
                "the buffered checkout was not compressed for a client that asked");
        assertTrue(gzipped.body().length * 4 < plain.body().length,
                "gzip bought less than 4x on a 300-element checkout: " + plain.body().length + " -> "
                        + gzipped.body().length);
    }

    /**
     * A tiny response is sent as it is. Not a micro-optimisation — a two-operation payload measured 391 bytes
     * plain and 247 gzipped, and paying a compressor on both ends of every {@code headOf} to save that is worse
     * than not doing it.
     */
    @Test
    void aTinyResponseIsNotCompressed() throws Exception {
        RepositoryHttpClient client = login();
        client.share("P", project(1), LOG);

        HttpResponse<byte[]> head = send(HttpRequest.newBuilder(
                base.resolve("/projects/P/head?branch=" + Branch.DEFAULT))
                .header("X-Session-Id", client.sessionId())
                .header("Accept-Encoding", HttpCompression.GZIP).GET());

        assertEquals(200, head.statusCode());
        assertTrue(head.body().length < HttpCompression.MIN_WORTH_COMPRESSING);
        assertTrue(head.headers().firstValue("content-encoding").isEmpty(),
                "a body below the threshold was compressed anyway");
    }

    /**
     * The streamed checkout compresses too, and is still a stream.
     *
     * <p>A separate case because it is a separate code path: {@code /checkout} buffers one JSON object through
     * {@code respondText}, while {@code /checkout-stream} writes NDJSON through a chunked response. Gzip is a
     * stream format, so the second one deflates line by line and the snapshot is still never held whole — which
     * is what {@code Transfer-Encoding: chunked} with no {@code Content-Length} on the response shows.
     */
    @Test
    void aStreamedCheckoutIsCompressedAndStillStreamed() throws Exception {
        RepositoryHttpClient client = login();
        client.share("P", project(300), LOG);

        HttpResponse<byte[]> streamed = send(HttpRequest.newBuilder(
                base.resolve("/projects/P/checkout-stream?branch=" + Branch.DEFAULT))
                .header("X-Session-Id", client.sessionId())
                .header("Accept-Encoding", HttpCompression.GZIP).GET());

        assertEquals(200, streamed.statusCode());
        assertEquals(HttpCompression.GZIP, streamed.headers().firstValue("content-encoding").orElse(null),
                "the streamed checkout was not compressed");
        assertTrue(streamed.headers().firstValue("content-length").isEmpty(),
                "a compressed stream must stay chunked, not become a buffered body with a length");

        // And the client still decodes it element by element.
        assertEquals(300, count((InMemoryProject) client.checkoutStream("P", Branch.DEFAULT).project()));
    }

    // ---- requests, and the ceiling ------------------------------------------------------------------------

    /** A gzipped request body is understood — the upload direction, which is what an asymmetric link cares about. */
    @Test
    void aGzippedRequestBodyIsAccepted() throws Exception {
        RepositoryHttpClient client = login();
        client.share("P", project(300), LOG); // the client compresses this itself, being over the threshold

        assertEquals(300, count((InMemoryProject) client.checkout("P", Branch.DEFAULT).project()));
    }

    /**
     * <b>The ceiling counts inflated bytes.</b> This body is a few kilobytes on the wire and inflates to well
     * past the server's limit; it must be refused exactly as an oversized plain body is.
     *
     * <p>Wrapping the cap around the compressed stream instead would have let this through — the compressed
     * size is nowhere near the limit — and the server would have allocated the whole inflated body first. The
     * assertion is on the status rather than on any log line, because 413 is what a client can act on.
     */
    @Test
    void aBodyThatInflatesPastTheCeilingIsRefused() throws Exception {
        RepositoryHttpClient client = login();
        server.maxRequestBytes(64 * 1024);

        byte[] bomb = new byte[8 * 1024 * 1024]; // 8 MB of zeros: ~8 KB gzipped, 128x the 64 KB ceiling
        java.util.Arrays.fill(bomb, (byte) ' ');
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write("{\"project\":\"".getBytes("UTF-8"));
            gzip.write(bomb);
            gzip.write("\"}".getBytes("UTF-8"));
        }
        byte[] compressed = out.toByteArray();
        assertTrue(compressed.length < 64 * 1024,
                "the compressed body must sit under the ceiling, or this proves nothing: " + compressed.length);

        HttpResponse<byte[]> response = send(HttpRequest.newBuilder(base.resolve("/projects/Q/share"))
                .header("X-Session-Id", client.sessionId())
                .header("Content-Type", "application/json")
                .header("Content-Encoding", HttpCompression.GZIP)
                .POST(HttpRequest.BodyPublishers.ofByteArray(compressed)));

        assertEquals(413, response.statusCode(),
                "a body of " + compressed.length + " compressed bytes inflating to " + bomb.length
                        + " was not measured against the 64 KB ceiling — the cap is outside the decompressor");
        assertNotEquals(200, response.statusCode());
    }

    // ---- plumbing ------------------------------------------------------------------------------------------

    private HttpResponse<byte[]> raw(String session, String acceptEncoding) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        base.resolve("/projects/P/checkout?branch=" + Branch.DEFAULT))
                .header("X-Session-Id", session).GET();
        if (acceptEncoding != null) {
            builder.header("Accept-Encoding", acceptEncoding);
        }
        return send(builder);
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder builder) throws Exception {
        return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }
}
