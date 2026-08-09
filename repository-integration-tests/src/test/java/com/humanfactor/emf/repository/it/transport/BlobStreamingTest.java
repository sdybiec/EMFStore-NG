package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.PayloadTooLargeException;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.blob.InMemoryBlobStore;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Streaming binary blob payloads over the transport (spec §14.6, §3.2): uploads stream into a
 * content-addressed store (with a size cap) and downloads stream back as raw bytes over a chunked
 * response, both without buffering the whole payload at the HTTP layer. Blob access requires an
 * authenticated session.
 */
class BlobStreamingTest {

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withBlobStore(new InMemoryBlobStore())
                .start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient loggedInClient() {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login("alice", "pw");
        return c;
    }

    @Test
    void blobRoundTripsAndDeduplicates() {
        RepositoryHttpClient client = loggedInClient();
        byte[] data = "the quick brown fox".getBytes();

        BlobRef ref = client.putBlob(data);
        assertArrayEquals(data, client.getBlob(ref));

        // Content-addressed: uploading identical content yields the same reference.
        assertEquals(ref, client.putBlob("the quick brown fox".getBytes()));
    }

    @Test
    void largeBlobStreamsUpAndDown() {
        RepositoryHttpClient client = loggedInClient();
        byte[] big = new byte[8 * 1024 * 1024]; // 8 MiB
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 31 + 7);
        }

        // Stream the upload from an InputStream and the download into an OutputStream.
        BlobRef ref = client.putBlob(new ByteArrayInputStream(big));
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        client.getBlob(ref, sink);

        assertArrayEquals(big, sink.toByteArray());
    }

    @Test
    void missingBlobIsNotFound() {
        RepositoryHttpClient client = loggedInClient();
        BlobRef absent = new BlobRef("0".repeat(64)); // a well-formed but unstored hash
        assertThrows(IllegalArgumentException.class, () -> client.getBlob(absent)); // 404
    }

    @Test
    void blobAccessRequiresAuthentication() {
        RepositoryHttpClient anonymous = new RepositoryHttpClient(baseUri,
                java.net.http.HttpClient.newBuilder().sslContext(tls).build());
        assertThrows(AuthenticationException.class, () -> anonymous.putBlob("nope".getBytes()));
    }

    @Test
    void overSizedUploadIsRejected() {
        server.maxBlobBytes(1024); // tiny cap
        RepositoryHttpClient client = loggedInClient();
        assertThrows(PayloadTooLargeException.class, () -> client.putBlob(new byte[4096]));
    }
}
