package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.clientkit.net.TrustStoreManager;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import java.net.URI;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves the {@link TrustStoreManager} actually <b>gates TLS trust</b> (P6 certificate management): a self-signed
 * server certificate is rejected by default (public-CA trust only), but connects once the user imports it into the
 * managed truststore — the client counterpart to EMFStore's certificate manager. Uses the shared self-signed test
 * keystore ({@code vellum-test.p12}) as the server's identity and the certificate the user imports.
 */
class CertificateTrustGatingTest {

    @TempDir
    Path tempDir;

    private RepositoryHttpServer server;
    private URI baseUri;
    private byte[] serverCertDer;

    @BeforeEach
    void securedHttpsServer() throws Exception {
        Path p12 = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        SSLContext serverTls = Tls.fromKeyStore(p12, "changeit".toCharArray());

        // The server's own certificate (what a client must trust to connect).
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        try (var in = java.nio.file.Files.newInputStream(p12)) {
            keyStore.load(in, "changeit".toCharArray());
        }
        serverCertDer = ((X509Certificate) keyStore.getCertificate("vellum")).getEncoded();

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, serverTls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void aSelfSignedServerIsTrustedOnlyAfterItsCertificateIsImported() {
        TrustStoreManager trustStore = new TrustStoreManager(tempDir.resolve("truststore.p12"));

        // 1. With no imported certificate, the managed trust is the JDK default — a self-signed server is rejected.
        assertTrue(trustStore.isEmpty(), "the truststore starts empty");
        RepositoryHttpClient rejected = RepositoryHttpClient.https(baseUri, trustStore.sslContext());
        assertThrows(RuntimeException.class, () -> rejected.login("alice", "pw"),
                "a self-signed server must not be trusted before its certificate is imported");

        // 2. Import the server's certificate; it is listed with its subject and validity.
        trustStore.importCertificate("vellum-server", serverCertDer);
        assertFalse(trustStore.isEmpty(), "the truststore is no longer empty");
        assertEquals(1, trustStore.certificates().size());
        TrustStoreManager.CertificateInfo info = trustStore.certificates().get(0);
        assertEquals("vellum-server", info.alias());
        assertTrue(info.subject() != null && !info.subject().isBlank(), "the subject is populated");
        assertTrue(info.notAfter().isAfter(info.notBefore()), "the certificate has a validity window");

        // 3. With the certificate imported, the same self-signed server now connects and authenticates.
        RepositoryHttpClient trusted = RepositoryHttpClient.https(baseUri, trustStore.sslContext());
        trusted.login("alice", "pw");
        assertTrue(trusted.listProjects().isEmpty(), "the trusted client can list projects");

        // 4. Removing the certificate empties the store (and would again reject the server).
        trustStore.deleteCertificate("vellum-server");
        assertTrue(trustStore.isEmpty(), "the truststore is empty after removal");
    }
}
