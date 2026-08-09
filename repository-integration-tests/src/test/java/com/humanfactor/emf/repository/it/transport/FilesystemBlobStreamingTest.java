package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.blob.FilesystemBlobStore;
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
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end streaming persistence (spec §14.6, §3.2): a large blob uploaded over the transport is
 * streamed straight to disk by the server's {@link FilesystemBlobStore} and streamed back down on
 * download — the payload is never buffered whole, and it lands as a content-addressed file that
 * outlives the request (durable). This is the production-shaped store standing in for the in-memory
 * default behind the same {@code withBlobStore} seam.
 */
class FilesystemBlobStreamingTest {

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @TempDir
    Path blobRoot;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withBlobStore(new FilesystemBlobStore(blobRoot))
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
    void largeBlobStreamsToDiskAndBackOverTheWire() throws Exception {
        RepositoryHttpClient client = loggedInClient();
        byte[] big = new byte[8 * 1024 * 1024]; // 8 MiB
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 17 + 3);
        }

        BlobRef ref = client.putBlob(new ByteArrayInputStream(big));

        // The upload landed on disk as a single content-addressed file under the store root.
        try (Stream<Path> files = Files.walk(blobRoot)) {
            long stored = files.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().equals(ref.hash()))
                    .count();
            assertEquals(1, stored, "blob streamed straight to a hash-named file on disk");
        }

        // And it streams back down intact.
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        client.getBlob(ref, sink);
        assertArrayEquals(big, sink.toByteArray());
    }

    @Test
    void blobsSurviveOnDiskForAFreshServerOverTheSameRoot() throws Exception {
        RepositoryHttpClient client = loggedInClient();
        byte[] data = "durable across restarts".getBytes();
        BlobRef ref = client.putBlob(data);

        server.stop(); // simulate a restart: new server, same on-disk blob root

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls)
                .withBlobStore(new FilesystemBlobStore(blobRoot))
                .start();
        baseUri = URI.create("https://localhost:" + server.port());

        RepositoryHttpClient reconnected = loggedInClient();
        assertTrue(Files.exists(blobRoot.resolve(ref.hash().substring(0, 2)).resolve(ref.hash())));
        assertArrayEquals(data, reconnected.getBlob(ref));
    }
}
