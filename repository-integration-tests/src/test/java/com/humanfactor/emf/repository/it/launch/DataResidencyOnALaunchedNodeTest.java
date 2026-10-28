package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>{@code vellum.governance.region} and its pins are what enforce data residency, which nothing asserted
 * on a launched node.</b>
 *
 * <h2>The gap</h2>
 *
 * {@code SecuredResidencyEnforcementTest} has seven tests over the enforcement itself — refusal, service,
 * unpinned tenants, every project-scoped verb, what an unauthorized caller learns, and residency being off
 * until configured. Every one of them constructs a {@code SecuredRepositoryService} and calls
 * {@code withResidency(...)} itself, so <b>every one is green on a node whose launcher never calls
 * {@code wireResidency}</b>. No test in the tree set the key: a grep for {@code VELLUM_GOVERNANCE_REGION}
 * across every test source matched nothing.
 *
 * <p>This is the fifth key-to-effect wire checked by the same question in this session and the one with the
 * worst failure mode. The others go quiet: an unmounted speculation channel, an unrun sweep, a cache that is
 * not shredded. <b>This one serves.</b> An operator who pins a tenant to {@code us-east} and runs this node in
 * {@code eu-west} is told nothing, sees no error, and the node answers every read of that tenant's data in
 * full — the one control here whose silent absence is a jurisdictional breach rather than a missing feature.
 *
 * <h2>Why 451 over the wire rather than the exception type</h2>
 *
 * The assertion is on the HTTP status the real request path returns, for two reasons. The refusal has to reach
 * the caller, and {@code RepositoryHttpServer} maps this one exception to <b>451 Unavailable For Legal
 * Reasons</b> deliberately — its own comment says 403 would be wrong because "nothing is wrong with the
 * caller's credentials, and a client retrying elsewhere (the correct remedy) must be able to tell the two
 * apart". A test that caught {@code ResidencyViolationException} in-process would assert the guard fires
 * without asserting that a client can act on it.
 *
 * <h2>Two launches, because residency refuses writes too</h2>
 *
 * The guard covers every project-scoped call, so a pinned-away node cannot be used to create the project the
 * refusal is about. Each test shares the project on an unpinned node over one H2 store, closes it, and
 * relaunches the same store with governance configured — which is also the real sequence: a fleet turns
 * residency on over data it already holds.
 */
class DataResidencyOnALaunchedNodeTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final String PROJECT = "euCoProject";

    @Test
    void aTenantPinnedToAnotherRegionIsRefusedOnALaunchedNode() throws Exception {
        String url = store("residency-refused");
        shareOnAnUnpinnedNode(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", "default=us-east")), datasource(url))) {
            HttpResponse<String> resp = checkout(node, PROJECT);
            assertEquals(451, resp.statusCode(),
                    "this node runs in eu-west, the tenant owning " + PROJECT + " is pinned to us-east, and the "
                            + "read was answered " + resp.statusCode() + " instead of 451. The launcher is not "
                            + "handing the ResidencyRegistry to SecuredRepositoryService -- so every pin an "
                            + "operator writes is inert, the node serves the tenant's data in full, and nothing "
                            + "says so. The seven SecuredResidencyEnforcementTest tests stay green through "
                            + "this, because each of them calls withResidency itself. Body: " + resp.body());

            assertTrue(resp.body().contains("us-east") && resp.body().contains("eu-west"),
                    "the refusal reached the caller without naming both regions, so a client cannot tell where "
                            + "to retry -- which is the reason this is 451 and not 403. Body: " + resp.body());
        }
    }

    /** No region configured ⇒ enforcement off, which is what gives the refusal above its meaning. */
    @Test
    void withNoRegionConfiguredTheSameReadIsServed() throws Exception {
        String url = store("residency-unconfigured");
        shareOnAnUnpinnedNode(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(
                config(url, Map.of("VELLUM_GOVERNANCE_TENANT_REGIONS", "default=us-east")), datasource(url))) {
            assertEquals(200, checkout(node, PROJECT).statusCode(),
                    "a node with pins but no region of its own refused the read, so residency is enforcing "
                            + "against something other than vellum.governance.region -- and the refusal above "
                            + "would then say nothing about that key. Absent means off, per the key's own "
                            + "documentation: a node that has not been told where it is cannot know whether it "
                            + "is the wrong place");
        }
    }

    /**
     * The pin, not the region key, is what refuses: same node, same project, the tenant pinned <em>here</em>.
     * Without this the test above would pass against a launcher that refused every read once a region was set,
     * which is a node that cannot serve anything rather than a node enforcing residency.
     */
    @Test
    void aTenantPinnedToThisNodesRegionIsServed() throws Exception {
        String url = store("residency-local");
        shareOnAnUnpinnedNode(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", "default=eu-west")), datasource(url))) {
            assertEquals(200, checkout(node, PROJECT).statusCode(),
                    "the tenant is pinned to this node's own region and the read was still refused: the "
                            + "registry is comparing something other than the two regions it was given");
        }
    }

    /**
     * <b>{@code vellum.governance.project-tenants} is what decides which pin applies.</b> The launcher resolves
     * a project's tenant through that map, falling back to {@code SingleTenantResolver.DEFAULT_TENANT} — and it
     * passes the same resolver encryption at rest and the tenant lifecycle use, because three controls
     * disagreeing about which tenant owns a project would be three answers to one question.
     *
     * <p>Asserted as a pair over one node: the mapped project is refused and an unmapped one, falling to the
     * unpinned default tenant, is served. Either half alone is satisfiable by a launcher that ignores the map.
     */
    @Test
    void theProjectToTenantMapIsWhatDecidesWhichPinApplies() throws Exception {
        String url = store("residency-mapped");
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient client = client(node);
            client.login("admin", "secret");
            client.share(PROJECT, seed(), LOG);
            client.share("unmappedProject", seed(), LOG);
        }

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_PROJECT_TENANTS", PROJECT + "=acme",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", "acme=us-east")), datasource(url))) {
            assertEquals(451, checkout(node, PROJECT).statusCode(),
                    "the project is mapped to tenant acme, acme is pinned to us-east, and this eu-west node "
                            + "served the read -- so the project-to-tenant map is not reaching the registry and "
                            + "a multi-tenant fleet's pins apply to nobody");
            assertEquals(200, checkout(node, "unmappedProject").statusCode(),
                    "an unmapped project was refused as well, so the refusal above is not evidence that the map "
                            + "was read: a launcher that pinned every project to acme would pass that assertion. "
                            + "An unmapped project falls to the default tenant, which nothing pins here, and an "
                            + "unpinned tenant is servable anywhere");
        }
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    /** One H2 store per test, kept alive past a node's close so the second launch reads the first's data. */
    private static String store(String name) {
        return "jdbc:h2:mem:" + name + "-" + System.nanoTime() + ";DB_CLOSE_DELAY=-1";
    }

    private static JdbcDataSource datasource(String url) {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url);
        return ds;
    }

    private static ServerLauncher.Config config(String jdbcUrl, Map<String, String> extra) {
        Map<String, String> env = new LinkedHashMap<>(Map.of(
                "VELLUM_REPOSITORY_PORT", "0",
                "VELLUM_ADMIN_PORT", "0",
                "VELLUM_USERS", "admin:secret",
                "VELLUM_OPERATORS", "admin",
                "VELLUM_DB_URL", jdbcUrl));
        env.putAll(extra);
        return ServerLauncher.Config.fromEnvironment(env);
    }

    /** The project has to exist before residency is turned on, because the guard refuses writes as well. */
    private static void shareOnAnUnpinnedNode(String url) {
        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of()), datasource(url))) {
            RepositoryHttpClient client = client(node);
            client.login("admin", "secret");
            client.share(PROJECT, seed(), LOG);
        }
    }

    private static RepositoryHttpClient client(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static InMemoryProject seed() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("e1"), "Node"));
        return project;
    }

    /**
     * A checkout over the real request path, read as a status rather than through the client's typed errors:
     * {@code RepositoryHttpClient} has no mapping for 451 and surfaces it as a generic {@code TransportException},
     * so the status is the only place the distinction the server drew survives.
     */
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
