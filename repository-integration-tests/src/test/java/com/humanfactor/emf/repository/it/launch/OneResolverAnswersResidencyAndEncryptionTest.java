package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Residency and encryption at rest must agree about which tenant owns a project, and nothing asserted that
 * they do.</b>
 *
 * <h2>The claim, and why its own comment is not evidence</h2>
 *
 * {@code ServerLauncher} builds one {@code tenantOfProject} resolver from
 * {@code vellum.governance.project-tenants} and hands it to <b>six</b> consumers: the shredding keyring, the
 * caching provider, residency, and the tenant lifecycle. The comment beside the residency call says why —
 * <em>"three controls disagreeing about which tenant owns a project would be three different answers to 'whose
 * data is this', which is the one question all of them exist to answer."</em> The comment is correct and is
 * not a test.
 *
 * <p>Both halves are covered <em>separately</em>. {@code CryptoShredTest} maps {@code acmeDocs=acme} and shows
 * a shred of {@code acme} making that project unreadable while {@code euCoDocs} still reads;
 * {@code DataResidencyOnALaunchedNodeTest} maps a project to {@code acme} and shows the pin on {@code acme}
 * refusing it.
 *
 * <p><b>This class first claimed those two cannot catch a launcher that builds two disagreeing resolvers, and
 * that was measured and found false.</b> Replacing the resolver handed to {@code wireResidency} reddens
 * {@code DataResidencyOnALaunchedNodeTest.theProjectToTenantMapIsWhatDecidesWhichPinApplies}; replacing the
 * one the keyring gets would redden {@code CryptoShredTest}. Each single-sided drift is already caught, and
 * the claim this class was written on does not survive its own first injection.
 *
 * <p>What that injection <em>did</em> find is in
 * {@code SecuredResidencyEnforcementTest.aSecondDifferentTenantResolverIsRefusedRatherThanOverwritingTheFirst}:
 * the injection left <b>this</b> test green, because configuring {@code vellum.tenants} installs a tenant
 * lifecycle whose own resolver argument overwrote the injected one in the single field both setters wrote.
 * That overwrite is now refused, and it is a unit-level invariant rather than anything a launched node can
 * show.
 *
 * <h2>What this test is therefore worth, stated narrowly</h2>
 *
 * It asserts the two controls agree <em>on one node about one project</em>, which is the case neither sibling
 * can reach: each sibling's fixture is internally consistent, so two resolvers that read the same key and
 * differ only in normalisation — case-folding, trimming, a different default — satisfy both siblings and
 * disagree here. That is a thinner claim than the one this file opened with, and it is the one the test
 * actually supports.
 *
 * <h2>What makes this assertable at all: both controls name the tenant</h2>
 *
 * {@code ResidencyViolationException} names the tenant it refused for, and the message reaches the caller in
 * the 451 body. A crypto-shred names the tenant it destroys. So the crossing can be asserted by <b>the same
 * tenant name appearing in both answers about one project</b> — residency refuses {@code lib} because
 * {@code acme} is pinned elsewhere, and shredding {@code acme} is what makes {@code lib} unreadable. No test
 * seam, no reflection, nothing exposed for the purpose.
 *
 * <h2>Three launches, and the unmapped control</h2>
 *
 * Residency guards writes as well as reads, so the pinned-away project cannot be created on the node that
 * refuses it, and a shredded project cannot be read on a node that refuses it either. Hence: share with no
 * region configured, relaunch pinned to read the 451, shred, relaunch unpinned to read the key failure. A
 * second project that the map does not mention runs the whole way through as the control — it is neither
 * pinned nor shredded, which is what distinguishes "this node answers about {@code acme}" from "this node is
 * broken".
 */
class OneResolverAnswersResidencyAndEncryptionTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final String MASTER = "test-master-secret-do-not-reuse";
    private static final String TENANT = "acme";
    private static final String MAPPED = "lib";        // project-tenants says this one belongs to acme
    private static final String UNMAPPED = "scratch";  // nothing maps it: the default tenant, unpinned

    @Test
    void theSameTenantIsNamedByTheResidencyRefusalAndByTheShredThatDisablesTheProject() throws Exception {
        String url = "jdbc:h2:mem:one-resolver-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
        JdbcDataSource ds = datasource(url);

        // 1. No region: both projects are created and encrypted, the mapped one under acme's key.
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            seed(node, MAPPED);
            seed(node, UNMAPPED);
        }

        // 2. Pinned away: residency refuses the mapped project and names the tenant it refused for.
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", TENANT + "=us-east")), ds)) {
            HttpResponse<String> refused = checkout(node, MAPPED);
            assertEquals(451, refused.statusCode(),
                    "residency served a project whose tenant is pinned to another region. Body: "
                            + refused.body());
            assertTrue(refused.body().contains("'" + TENANT + "'"),
                    "residency refused " + MAPPED + " without naming " + TENANT + ", so this test cannot "
                            + "compare the two controls' answers at all. That is the whole mechanism here: the "
                            + "refusal has to say whose data it thinks this is. Body: " + refused.body());

            assertEquals(200, checkout(node, UNMAPPED).statusCode(),
                    "a project the map does not mention was refused too, so the refusal above is not about "
                            + "the mapping -- it would pass against a node that pinned everything");

            SessionId operator = node.sessions().login(new Credentials("admin", "secret")).id();
            node.admin().deleteTenant(operator, TENANT, TENANT);
        }

        // 3. Unpinned again, after the shred: the key is gone for whichever projects encryption thought were
        //    acme's. If that set does not include the project residency named, the two resolvers disagree.
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), ds)) {
            int mapped = checkout(node, MAPPED).statusCode();
            assertTrue(mapped >= 500,
                    "shredding " + TENANT + " left " + MAPPED + " readable (HTTP " + mapped + "), and residency "
                            + "had just refused that same project *because it belongs to " + TENANT + "*. So the "
                            + "two controls disagree about who owns it: the launcher is handing them different "
                            + "project-to-tenant resolvers, and the pins protect data that is not encrypted for "
                            + "the tenant pinned -- while a shred destroys keys for data residency believes "
                            + "belongs to somebody else");

            assertEquals(200, checkout(node, UNMAPPED).statusCode(),
                    "the unmapped project is unreadable after a shred of " + TENANT + " as well, so the node is "
                            + "broken rather than discriminating and the assertion above says nothing about the "
                            + "resolver");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /**
     * Encryption at rest over one H2 store, with {@code lib} mapped to {@code acme} and {@code scratch} left
     * out of the map on purpose. The region keys are added per launch, because a pinned-away node refuses the
     * writes the fixture needs.
     */
    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl,
                "VELLUM_KEYRING_MASTER", MASTER,
                "VELLUM_ENCRYPTION_AT_REST", "true",
                "VELLUM_TENANTS", TENANT,
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", MAPPED + "=" + TENANT));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    /** Shares a project and commits once, so there is history encrypted under whichever key the node chose. */
    private static void seed(ServerLauncher.Node node, String projectId) {
        RepositoryHttpClient client = new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
        client.login("admin", "secret");
        InMemoryProject project = new InMemoryProject();
        ModelElementId book = ModelElementId.fromString("b0");
        project.addElement(ModelElement.create(book, "Book"));
        VersionId head = client.share(projectId, project, LOG);
        client.commit(projectId, Branch.DEFAULT, head,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "confidential")), LOG), LOG);
    }

    /** A checkout read as a status, because the two failures being compared are a 451 and a 5xx. */
    private static HttpResponse<String> checkout(ServerLauncher.Node node, String projectId) throws Exception {
        SessionId session = node.sessions().login(new Credentials("admin", "secret")).id();
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + node.repositoryPort()
                                + "/projects/" + projectId + "/checkout?branch=trunk"))
                        .header("X-Session-Id", session.value())
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
