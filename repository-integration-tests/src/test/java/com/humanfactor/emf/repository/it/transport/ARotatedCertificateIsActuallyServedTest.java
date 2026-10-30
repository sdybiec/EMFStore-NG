package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;

import java.net.URI;
import java.net.http.HttpClient;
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
 * <p>{@code TlsRotationOnALaunchedNodeTest} does not close it either: it rotates every port on a live node and
 * asserts each keeps <b>serving</b>, with the same keystore on both sides of the reload, so the identity it
 * presents afterwards is never compared to anything.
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
    void aReloadSwapsTheIdentityEveryTlsPortPresents(@TempDir Path dir) throws Exception {
        // Two identities, generated once and reused across the three cases: keytool is the slow part.
        Path before = generateKeystore(dir, "before", "CN=vellum-before");
        Path after = generateKeystore(dir, "after", "CN=vellum-after");

        for (Port port : Port.values()) {
            assertRotationIsServed(dir, port, before, after);
        }
    }

    /** Which port is TLS in one case, and how to ask it whether a given trust is served. */
    private enum Port { REPOSITORY, ADMIN, BINARY }

    /**
     * One port TLS at a time — the same reason the per-port re-read test launches three times. With a single
     * context configured, a refusal can only have come from the port under test, and the shared
     * {@code reloadTls} Runnable cannot satisfy the assertion through a sibling.
     */
    private static void assertRotationIsServed(Path dir, Port which, Path before, Path after) throws Exception {
        Path rotating = dir.resolve("rotating-" + which + ".p12");
        Files.copy(before, rotating, StandardCopyOption.REPLACE_EXISTING);

        SSLContext trustsBefore = Tls.fromKeyStore(before, "changeit".toCharArray());
        SSLContext trustsAfter = Tls.fromKeyStore(after, "changeit".toCharArray());

        String ks = rotating.toString();
        boolean binary = which == Port.BINARY;
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, binary ? 0 : -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                which == Port.ADMIN ? ks : null, which == Port.ADMIN ? "changeit" : null,
                which == Port.REPOSITORY ? ks : null, which == Port.REPOSITORY ? "changeit" : null,
                binary ? ks : null, binary ? "changeit" : null, 10, null);
        assertTrue(cfg.isRepositoryTls() == (which == Port.REPOSITORY)
                        && cfg.isAdminTls() == (which == Port.ADMIN)
                        && cfg.isHessianTls() == binary,
                which + ": exactly one port must be TLS, or a refusal below could come from another port's "
                        + "context");

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            assertTrue(served(node, which, trustsBefore),
                    which + ": the port does not serve the certificate it was started with, so nothing below "
                            + "is about a rotation");
            assertFalse(served(node, which, trustsAfter),
                    which + ": a client trusting only the OTHER certificate was served, so these two "
                            + "identities are not distinguishable and the rotation cannot be observed through "
                            + "trust");

            // The control: the bytes on disk change, and nothing is reloaded.
            Files.copy(after, rotating, StandardCopyOption.REPLACE_EXISTING);
            assertTrue(served(node, which, trustsBefore),
                    which + ": replacing the keystore file changed what the port serves WITHOUT a reload, so "
                            + "it re-reads per connection and the reload below is not what rotates anything");
            assertFalse(served(node, which, trustsAfter),
                    which + ": the new certificate was served before any reload, so the step after it proves "
                            + "nothing about reloadTls()");

            node.reloadTls();

            assertTrue(served(node, which, trustsAfter),
                    which + ": after a reload the port does not serve the rotated certificate. The reload re-read the "
                            + "file -- that is asserted elsewhere -- and did not install what it read, so an "
                            + "operator rotating a certificate is told it succeeded and the old identity keeps "
                            + "going out until it expires");
            assertFalse(served(node, which, trustsBefore),
                    which + ": the port still serves the OLD certificate after the rotation, so the reload added an "
                            + "identity rather than replacing one -- a revoked certificate would stay "
                            + "acceptable for the life of the process");
        }
    }

    /**
     * Whether a client trusting {@code trust} can complete a handshake and a real request against the TLS port.
     *
     * <p><b>The refusal is converted here, at the probe, and not at each assertion.</b> This test first asserted
     * with {@code assertEquals}/{@code assertThrows} around the call, and the injection below — a reload that
     * reads the keystore and installs nothing — produced an <em>error</em> rather than a failure: the handshake
     * threw inside the argument to {@code assertEquals}, so the comparison never ran and the stack replaced the
     * sentence. That was the third time in this session a probe that can throw had been wrapped at the wrong
     * level. Wrapping the comparison is not wrapping the call, and a boolean probe makes the mistake
     * unavailable.
     *
     * <p>Each port is driven over its own protocol, because "serving" means answering, not accepting a socket:
     * the repository and admin ports authenticate over HTTPS, and the binary port takes a session from the
     * plaintext repository port — which is plaintext in that case, since exactly one port is TLS — and then
     * makes a Hessian call over TLS.
     */
    private static boolean served(ServerLauncher.Node node, Port which, SSLContext trust) {
        try {
            switch (which) {
                case REPOSITORY -> RepositoryHttpClient.https(
                        URI.create("https://localhost:" + node.repositoryPort()), trust).login("admin", "admin");
                case ADMIN -> AdminHttpClient.https(
                        URI.create("https://localhost:" + node.adminPort()), trust).login("admin", "admin");
                case BINARY -> {
                    String session = new RepositoryHttpClient(
                            URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                            .login("admin", "admin");
                    new VellumHessianClient(URI.create("https://localhost:" + node.hessianPort()), trust)
                            .useSession(session).projects().listProjects();
                }
                default -> throw new AssertionError(which);
            }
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
