package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The binary port speaks TLS when a keystore is configured — which nothing asserted.</b>
 *
 * <h2>How this was found</h2>
 *
 * Not by reading the transport. {@code VellumConfigKeys} declares 76 configuration keys, and a scan for each
 * key's constant, its dotted name and its {@code VELLUM_*} environment spelling across every Java test found
 * <b>three</b> that no test names at all. One, {@code vellum.ui.dir}, is driven by a browser tier
 * ({@code run-spa-server-ui.mjs}) rather than by Java, so it is covered where it belongs. The other two are
 * {@code vellum.hessian.tls.keystore} and {@code vellum.hessian.tls.password}, and they appeared in exactly two
 * files in the whole repository: the key registry and {@code ServerLauncher}.
 *
 * <p><b>The conclusion drawn from that was wrong, and is corrected here rather than quietly dropped.</b> This
 * javadoc originally said the binary port's TLS "had no evidence behind it … never once connected to".
 * {@code TlsRotationOnALaunchedNodeTest} had been connecting to it over TLS and asserting it serves, since
 * before this test was written. The scan was right that no test <em>names</em> those keys and the inference was
 * wrong: that test builds its {@code ServerLauncher.Config} <b>positionally</b>, so the keystore reaches the
 * eighteenth argument and no key name appears anywhere. <b>Name-matching cannot see positional construction.</b>
 *
 * <p>What this test does add, which that one does not: the binary port TLS <b>in isolation</b> — the other two
 * ports plaintext, so a failure here cannot be a general TLS problem — and the <b>negative half</b>, that a
 * plaintext Hessian client cannot drive the port. Without the second, "it works over TLS" would also be true of
 * a port still serving cleartext beside it.
 *
 * <h2>What is asserted</h2>
 *
 * A node with the Hessian keystore set, and only that keystore — the other two ports stay plaintext, so a
 * failure here cannot be a general TLS problem — then a real Hessian call over it: share a project and check
 * out the version that comes back. The negative half matters as much: a plaintext Hessian client must
 * <b>not</b> be able to drive the port, or "it works over TLS" would also be true of a port still serving
 * cleartext beside it.
 */
class TheBinaryPortServesTlsWhenConfiguredTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    @Test
    void aHessianClientDrivesTheBinaryPortOverTlsAndAPlaintextOneCannot() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());

        // Only the Hessian keystore is set: the repository and admin ports stay plaintext, which is what makes a
        // failure here specific to the binary port rather than to TLS in general.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                null, null, null, null, keystore.toString(), "changeit", 10, null);
        assertTrue(cfg.isHessianTls(),
                "the config does not consider the binary port TLS-enabled with a keystore set, so everything "
                        + "below would be asserting plaintext behaviour under a TLS name");

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            String session = new RepositoryHttpClient(
                    URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                    .login("admin", "admin");

            SSLContext tls = Tls.fromKeyStore(keystore, "changeit".toCharArray());
            VellumHessianClient secure = new VellumHessianClient(
                    URI.create("https://localhost:" + node.hessianPort()), tls).useSession(session);

            // The TLS call is wrapped because a port that is NOT serving TLS fails it by throwing from the
            // handshake, and an escaped SSL exception is a stack trace where a sentence should be. Hardened for
            // the same reason the cross-origin tier was earlier in this session: the regression this half exists
            // to catch is exactly the one that would otherwise print least.
            VersionId shared;
            try {
                shared = secure.projects().share("lib", library(), LOG, null, null, null).id();
                assertEquals(shared, secure.sync().headOf("lib", Branch.DEFAULT),
                        "a Hessian client trusting the keystore shared a project over the binary port but could "
                                + "not read back the version it was given, so the TLS connector is serving "
                                + "something other than the repository it fronts");
            } catch (RuntimeException refused) {
                throw new AssertionError("a Hessian client trusting the configured keystore could not drive the "
                        + "binary port at all. vellum.hessian.tls.keystore is set and cfg.isHessianTls() agrees, "
                        + "so the keystore is parsed and the port is not serving it: " + refused, refused);
            }

            VellumHessianClient plaintext = new VellumHessianClient(
                    URI.create("http://localhost:" + node.hessianPort())).useSession(session);
            assertThrows(RuntimeException.class,
                    () -> plaintext.sync().headOf("lib", Branch.DEFAULT),
                    "a plaintext Hessian client drove a port configured for TLS. Then the assertion above says "
                            + "nothing about TLS: the port is either serving cleartext as well, or serving it "
                            + "instead and the https client succeeded by some other route");
        }
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }
}
