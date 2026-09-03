package com.humanfactor.emf.repository.it.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.net.ssl.SSLContext;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.AdminHttpClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * An operator rotates this node's certificates and every TLS port keeps serving — including the Hessian one.
 *
 * <h2>What was actually wrong</h2>
 * Not a Hessian gap, in the end. PROD-12's zero-downtime rotation shipped as {@code ReloadableSslContext}, and
 * both the Jetty and JDK servers accept one, and {@code TlsRotationTest} exercises it — by constructing one
 * itself. <b>Nothing in any production source tree ever built one.</b> {@code ServerLauncher} handed every port
 * a fixed {@code SSLContext}, so on a launched node a certificate renewal meant a restart, and the rotation
 * claim was true only of code no deployment ran.
 *
 * <p>It is the shape the readiness audit was written for — a control that exists, is tested, and is not
 * installed — and the reachability guard could not see it, because the class <em>is</em> referenced by
 * production code ({@code JettyHttpServer} takes one). Reachable by reference, never constructed: asking "does
 * anything mention this?" and asking "does the composition root build one?" are different questions, and only
 * the first had been asked.
 *
 * <p>So this test boots a real node rather than assembling a server, and rotates through the operator surface
 * rather than by calling the context directly. Those are the two things a test of the capability itself cannot
 * check, and they are exactly where it was broken.
 */
class TlsRotationOnALaunchedNodeTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    @Test
    void anOperatorRotatesEveryTlsPortOnALiveNodeIncludingHessian() throws Exception {
        Path keystore = Path.of(getClass().getResource("/transport/vellum-test.p12").toURI());
        SSLContext trust = Tls.fromKeyStore(keystore, "changeit".toCharArray());

        // All three ports on TLS from the same keystore — the shape a rotation has to cover at once.
        ServerLauncher.Config cfg = new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4,
                keystore.toString(), "changeit",      // admin
                keystore.toString(), "changeit",      // repository
                keystore.toString(), "changeit",      // hessian
                10, null);

        try (ServerLauncher.Node node = ServerLauncher.launch(cfg)) {
            RepositoryHttpClient repo = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + node.repositoryPort()), trust);
            String session = repo.login("admin", "admin");
            VersionId base = repo.share("lib", library(), LOG);

            HttpClient http = HttpClient.newBuilder().sslContext(trust).build();
            VellumHessianClient vellum = new VellumHessianClient(
                    URI.create("https://localhost:" + node.hessianPort()), http).useSession(session);
            assertEquals(base, vellum.sync().headOf("lib", Branch.DEFAULT), "the Hessian port serves over TLS");

            // The rotation an operator actually performs: a privileged call on the admin port, over TLS.
            AdminHttpClient admin = new AdminHttpClient(
                    URI.create("https://localhost:" + node.adminPort()), http);
            admin.login("admin", "admin");
            admin.reloadTls();
            assertTrue(admin.recentAudit(20).stream().anyMatch(e -> e.action().equals("node-tls-reload")),
                    "the rotation is on the audit trail — a cert change belongs on a timeline");

            // Every port still handshakes and still serves afterwards. New connections, so each one negotiates
            // against whatever the connector is presenting now rather than reusing a session from before.
            RepositoryHttpClient afterRepo = RepositoryHttpClient.https(
                    URI.create("https://localhost:" + node.repositoryPort()), trust);
            afterRepo.login("admin", "admin");
            assertEquals(base, afterRepo.headOf("lib", Branch.DEFAULT), "the repository port survived");

            VellumHessianClient afterHessian = new VellumHessianClient(
                    URI.create("https://localhost:" + node.hessianPort()),
                    HttpClient.newBuilder().sslContext(trust).build()).useSession(session);
            assertEquals(base, afterHessian.sync().headOf("lib", Branch.DEFAULT), "the Hessian port survived");
            assertEquals(List.of("lib"), afterHessian.projects().listProjects());

            AdminHttpClient afterAdmin = new AdminHttpClient(
                    URI.create("https://localhost:" + node.adminPort()),
                    HttpClient.newBuilder().sslContext(trust).build());
            afterAdmin.login("admin", "admin");
            assertNotNull(afterAdmin.nodeReadiness(), "the admin port survived");
        }
    }

    /**
     * A node with no certificate refuses the rotation instead of reporting one.
     *
     * <p>The refusal is the half worth having, and it is the half I first got wrong: the launcher wired the
     * command unconditionally, so a plaintext node ran an empty rotation and answered "reloaded". An operator
     * who is told a certificate was replaced when nothing changed finds out when the old one expires, by which
     * point the reassuring answer is months old. The command is now wired only when the node has something to
     * rotate, and answers {@code 501} otherwise.
     */
    @Test
    void aNodeWithNoCertificateRefusesTheRotationRatherThanReportingOne() {
        ServerLauncher.Config plaintext = new ServerLauncher.Config(0, 0, -1, null, null, null,
                Map.of("admin", "admin"), Set.of("admin"), ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);

        try (ServerLauncher.Node node = ServerLauncher.launch(plaintext)) {
            AdminHttpClient admin = new AdminHttpClient(
                    URI.create("http://localhost:" + node.adminPort()), HttpClient.newHttpClient());
            admin.login("admin", "admin");

            assertThrows(RuntimeException.class, admin::reloadTls,
                    "a plaintext node must refuse a rotation, not perform an empty one");
            assertTrue(admin.recentAudit(20).stream().noneMatch(e -> e.action().equals("node-tls-reload")),
                    "and must not record one either: " + admin.recentAudit(20));
        }
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }
}
