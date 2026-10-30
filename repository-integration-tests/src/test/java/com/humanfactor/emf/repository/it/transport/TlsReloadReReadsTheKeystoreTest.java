package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.api.admin.NodeState;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code tls-reload} re-reads the keystore from disk, and one call covers every TLS port.</b>
 *
 * <h2>The gap</h2>
 *
 * Certificate rotation without a restart is what {@code Node.reloadTls()} and the
 * {@code POST /admin/node/tls-reload} route exist for: each configured port holds a
 * {@code ReloadableSslContext} and the reload swaps them.
 *
 * <p><b>This javadoc claimed "no test asserted it on any of the three ports", and that was false.</b>
 * {@code TlsRotationOnALaunchedNodeTest} rotates all three on a live node through the operator route, asserts
 * the {@code node-tls-reload} audit record, asserts every port keeps serving afterwards, and covers a node with
 * no certificate refusing the rotation rather than reporting one. The claim was made without grepping the test
 * tree for {@code reloadTls} at all — only {@code ServerLauncher} was searched.
 *
 * <p>What is genuinely new here is narrower and worth having: that test proves the ports <b>survive</b> a
 * reload. It does not change the keystore, so it cannot distinguish a reload that re-reads the configured path
 * from one that reuses the context it already holds — which is the operator-reassured-by-a-no-op failure. That
 * is what this adds, per port.
 *
 * <p>The launcher states the failure it is worried about, in the comment on wiring the command only when
 * something is rotatable: *"an operator told the certificate was reloaded when nothing changed, which is
 * discovered when the old one expires and the reassuring log line is months old."* That is the shape to test —
 * not whether the call returns, but whether it <b>reads</b>.
 *
 * <h2>Why this needs no second certificate</h2>
 *
 * The obvious test is "rotate to a different cert and watch the port serve it", and it needs two keystores; the
 * repository ships one. <b>Re-reading is observable without a second cert.</b> Point the node at a copy, delete
 * the copy, and call the reload: a reload that genuinely re-reads the configured path must fail, and one that
 * returns happily is reusing a context it already had — which is exactly the operator-reassured-by-a-no-op
 * failure above, in the form it can be caught in.
 *
 * <p>So the assertion is the pair, and neither half means much alone. A reload with the file <em>present</em>
 * must leave all three ports serving — otherwise "reload re-reads" would also be satisfied by a reload that
 * destroys the connector. A reload with the file <em>absent</em> must raise.
 *
 * <h2>All three ports, from one keystore and one reload — and why the re-read is checked separately</h2>
 *
 * The repository, admin and binary ports are configured from the same file, which is what makes one reload
 * call's effect checkable across all of them — the launcher's own comment says the contexts are "shared by
 * whichever server binds that socket, so Node.reloadTls can swap all of them at once", and that sentence had no
 * test either.
 */
class TlsReloadReReadsTheKeystoreTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    @Test
    void aReloadReReadsTheKeystoreAndKeepsEveryTlsPortServing(@TempDir Path dir) throws Exception {
        Path shipped = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        Path rotating = dir.resolve("rotating.p12");
        Files.copy(shipped, rotating, StandardCopyOption.REPLACE_EXISTING);

        // All three ports from the same file: one reload call, three contexts to swap.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                rotating.toString(), "changeit", rotating.toString(), "changeit",
                rotating.toString(), "changeit", 10, null);
        assertTrue(cfg.isRepositoryTls() && cfg.isAdminTls() && cfg.isHessianTls(),
                "all three ports should be TLS with every keystore set, or the reload below has less to swap "
                        + "than this test claims to cover");

        SSLContext trust = Tls.fromKeyStore(rotating, "changeit".toCharArray());

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            // Before: every port serves, so a failure after the reload is about the reload.
            VersionId shared = serveAll(node, trust, "before");

            // A reload with the keystore in place must not disturb anything. Without this half, "the reload
            // re-reads" would be satisfied by a reload that tears the connector down.
            node.reloadTls();
            assertEquals(shared, serveAll(node, trust, "after a reload"),
                    "a reload with the keystore unchanged altered what the ports serve");

        }
    }

    /**
     * <b>Each port re-reads, asserted one port at a time — because the combined form could not tell them
     * apart.</b>
     *
     * <p>This started as one assertion inside the test above: delete the keystore, call {@code reloadTls()},
     * require a throw. It passed, and then <b>an injection that stopped the repository port re-reading left it
     * green</b> — because the reload swaps all three contexts from the same path, so the admin or binary port
     * threw instead and the assertion was satisfied by a port other than the broken one. The claim it could
     * actually support was "some configured port re-reads", while the javadoc above said "every TLS port".
     *
     * <p>So the re-read is checked with exactly <b>one</b> port TLS at a time. Three launches instead of one,
     * for the only reason that matters: with a single context to swap, the throw can only have come from the
     * port under test.
     */
    @Test
    void everyPortsReloadReReadsItsOwnKeystore(@TempDir Path dir) throws Exception {
        assertReloadReReads(dir, "repository", true, false, false);
        assertReloadReReads(dir, "admin", false, true, false);
        assertReloadReReads(dir, "binary", false, false, true);
    }

    private static void assertReloadReReads(Path dir, String label, boolean repo, boolean admin, boolean binary)
            throws Exception {
        Path shipped = Path.of(TlsReloadReReadsTheKeystoreTest.class
                .getResource("/transport/vellum-test.p12").toURI());
        Path rotating = dir.resolve(label + ".p12");
        Files.copy(shipped, rotating, StandardCopyOption.REPLACE_EXISTING);
        String ks = rotating.toString();

        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(), null, null, 5, 4,
                admin ? ks : null, admin ? "changeit" : null,
                repo ? ks : null, repo ? "changeit" : null,
                binary ? ks : null, binary ? "changeit" : null, 10, null);
        assertTrue(cfg.isRepositoryTls() == repo && cfg.isAdminTls() == admin && cfg.isHessianTls() == binary,
                "the " + label + " case did not configure exactly the port it names, so a throw below could "
                        + "come from another port's context -- which is the defect this split exists to fix");

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            node.reloadTls(); // with the file present: must not raise
            Files.delete(rotating);
            RuntimeException refused = assertThrows(RuntimeException.class, node::reloadTls,
                    "the " + label + " port's tls-reload succeeded with its keystore deleted, so it did not "
                            + "re-read the path -- an operator rotating that certificate would be told it was "
                            + "reloaded while the node kept serving the old one until it expired");
            assertNotNull(refused.getMessage(),
                    "the " + label + " refusal carries no message, so an operator learns only that something "
                            + "failed");
            assertTrue(refused.getMessage().contains(label + ".p12")
                            || String.valueOf(refused.getCause()).contains(label + ".p12"),
                    "the " + label + " refusal does not name the keystore it could not read, which is the one "
                            + "thing an operator needs from it: " + refused);
        }
    }

    /** Drives all three TLS ports, returning the shared version so the caller can compare across a reload. */
    private static VersionId serveAll(ServerLauncher.Node node, SSLContext trust, String when) {
        RepositoryHttpClient repo = RepositoryHttpClient.https(
                URI.create("https://localhost:" + node.repositoryPort()), trust);
        String session = repo.login("admin", "admin");

        AdminHttpClient admin = AdminHttpClient.https(
                URI.create("https://localhost:" + node.adminPort()), trust);
        admin.login("admin", "admin");
        assertEquals(NodeState.RUNNING, admin.nodeReadiness().state(),
                "the admin port did not answer over TLS " + when);

        VellumHessianClient binary = new VellumHessianClient(
                URI.create("https://localhost:" + node.hessianPort()), trust).useSession(session);

        String project = "lib-" + when.replace(' ', '-');
        VersionId head = binary.projects().share(project, library(), LOG, null, null, null).id();
        assertEquals(head, binary.sync().headOf(project, Branch.DEFAULT),
                "the binary port did not serve a share/read round trip over TLS " + when);
        assertEquals(head, repo.checkout(project, Branch.DEFAULT).version(),
                "the repository port did not serve the version the binary port had just written " + when);
        return head;
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }
}
