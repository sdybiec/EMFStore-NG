package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A rotated certificate reaches the handshake — the claim the re-read test could not make.</b>
 *
 * <h2>What was missing</h2>
 *
 * {@code TlsReloadReReadsTheKeystoreTest} proves the reload <em>re-reads the configured path</em>, by deleting
 * the file and requiring a refusal. That is the operator-reassured-by-a-no-op failure, and it is not the whole
 * claim: re-reading a path says nothing about whether the identity the port presents afterwards is the new one.
 * A reload could read the file, parse it, and install nothing.
 *
 * <p>That gap was recorded as open, with the reason: it needs a <b>second certificate</b>, and the repository
 * ships one keystore. The cost was overestimated. {@code keytool} is part of the JDK the tests already run on,
 * so generating a second identity is a process spawn and not a build dependency — and this module already
 * spawns processes in {@code OrphanReapOverProcessTest} and {@code DeadApiScanLedgerExclusionTest}.
 *
 * <h2>Asserted through trust, so nothing has to be waved through</h2>
 *
 * The obvious instrument is a socket that accepts any certificate and reports what it was shown. This does not
 * use one. {@link Tls#fromKeyStore} installs both key <em>and</em> trust managers from one PKCS#12, so a client
 * built from keystore A trusts exactly A's certificate and nothing else — which turns "which identity is the
 * port serving" into a pair of connections that must succeed and fail the right way round:
 *
 * <ol>
 *   <li>Serving A: a client trusting A is served; a client trusting B is refused.</li>
 *   <li>The file on disk is replaced by B, <b>and nothing is reloaded</b>: A must still be served and B still
 *       refused. This is the control that makes step 4 attributable — without it, a port that re-read its
 *       keystore on every connection would pass this test while having no rotation mechanism at all.</li>
 *   <li>{@code reloadTls()}.</li>
 *   <li>Serving B: the client trusting B is served, and the client trusting A is now <b>refused</b>.</li>
 * </ol>
 *
 * <p>The last clause matters as much as the first. A port that ended up presenting both identities — a context
 * that accumulated key managers rather than replacing them — would serve B and keep serving A, and only the
 * refusal catches it.
 */
class ARotatedCertificateIsActuallyServedTest {

    @Test
    void aReloadSwapsTheIdentityThePortPresents(@TempDir Path dir) throws Exception {
        Path before = generateKeystore(dir, "before", "CN=vellum-before");
        Path after = generateKeystore(dir, "after", "CN=vellum-after");

        Path rotating = dir.resolve("rotating.p12");
        Files.copy(before, rotating, StandardCopyOption.REPLACE_EXISTING);

        SSLContext trustsBefore = Tls.fromKeyStore(before, "changeit".toCharArray());
        SSLContext trustsAfter = Tls.fromKeyStore(after, "changeit".toCharArray());

        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                null, null, rotating.toString(), "changeit", null, null, 10, null);
        assertTrue(cfg.isRepositoryTls(), "the repository port must be TLS or there is no identity to rotate");

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            int port = node.repositoryPort();

            assertTrue(served(port, trustsBefore),
                    "the port does not serve the certificate it was started with, so nothing below is about a "
                            + "rotation");
            assertFalse(served(port, trustsAfter),
                    "a client trusting only the OTHER certificate was served, so these two identities are not "
                            + "distinguishable and the rotation cannot be observed through trust");

            // The control: the bytes on disk change, and nothing is reloaded.
            Files.copy(after, rotating, StandardCopyOption.REPLACE_EXISTING);
            assertTrue(served(port, trustsBefore),
                    "replacing the keystore file changed what the port serves WITHOUT a reload, so the port "
                            + "re-reads per connection and the reload below is not what rotates anything");
            assertFalse(served(port, trustsAfter),
                    "the new certificate was served before any reload, so step four proves nothing about "
                            + "reloadTls()");

            node.reloadTls();

            assertTrue(served(port, trustsAfter),
                    "after a reload the port does not serve the rotated certificate. The reload re-read the "
                            + "file -- that is asserted elsewhere -- and did not install what it read, so an "
                            + "operator rotating a certificate is told it succeeded and the old identity keeps "
                            + "going out until it expires");
            assertFalse(served(port, trustsBefore),
                    "the port still serves the OLD certificate after the rotation, so the reload added an "
                            + "identity rather than replacing one -- a revoked certificate would stay "
                            + "acceptable for the life of the process");
        }
    }

    /**
     * Whether a client trusting {@code trust} can complete a handshake and a real request against the port.
     *
     * <p><b>The refusal is converted here, at the probe, and not at each assertion.</b> This test first asserted
     * with {@code assertEquals}/{@code assertThrows} around the call, and the injection below — a reload that
     * reads the keystore and installs nothing — produced an <em>error</em> rather than a failure: the handshake
     * threw inside the argument to {@code assertEquals}, so the comparison never ran and the stack replaced the
     * sentence. That is the third time in this session a probe that can throw has been wrapped at the wrong
     * level. Wrapping the comparison is not wrapping the call, and a boolean probe makes the distinction
     * impossible to get wrong again.
     */
    private static boolean served(int port, SSLContext trust) {
        try {
            RepositoryHttpClient.https(URI.create("https://localhost:" + port), trust)
                    .login("admin", "admin");
            return true;
        } catch (RuntimeException refused) {
            return false;
        }
    }

    /**
     * A self-signed PKCS#12 with its own distinguished name, via the JDK's own {@code keytool}.
     *
     * <p>Spawning it rather than building a certificate in-process because the public JDK API has no
     * certificate builder — the classes that do live in {@code sun.security.x509} and are not exported — and
     * the alternative is a new test dependency for two certificates.
     */
    private static Path generateKeystore(Path dir, String name, String dname) throws Exception {
        Path keystore = dir.resolve(name + ".p12");
        Process keytool = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "vellum", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "2", "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass", "changeit", "-keypass", "changeit",
                "-dname", dname, "-ext", "SAN=dns:localhost,ip:127.0.0.1")
                .redirectErrorStream(true)
                .start();
        String output = new String(keytool.getInputStream().readAllBytes());
        assertTrue(keytool.waitFor(60, TimeUnit.SECONDS), "keytool did not finish: " + output);
        assertEquals(0, keytool.exitValue(), "keytool failed generating " + name + ": " + output);
        assertTrue(Files.size(keystore) > 0, "keytool wrote an empty keystore for " + name);
        return keystore;
    }
}
