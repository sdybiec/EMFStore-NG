package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.ResidencyViolationException;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
 * <p>Both halves are now asserted, and they are not the same claim. The status tests below read the wire; the
 * typed test reads what a Java caller catches. The client's mapping was added after this class first recorded
 * that it was missing — a jurisdictional refusal arrived as {@code TransportException("server error 451: …")},
 * so a caller's only way to act on it was to match a message, while 423, 429 and both flavours of 503 all had
 * types.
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

            // The server's half of the structured refusal, asserted on the wire rather than through the
            // client. Both halves failing the same way is what makes this worth separating: an injection that
            // stops the server emitting and one that stops the client reading produce the identical failure in
            // the typed test below, so neither is localised by it. Here the headers are read off the response.
            assertEquals("default", resp.headers().firstValue("X-Vellum-Residency-Tenant").orElse(null),
                    "the 451 carried no X-Vellum-Residency-Tenant, so every client -- Java, browser or RPC -- "
                            + "is back to parsing the message for the one fact that says whose data this is");
            assertEquals("us-east", resp.headers().firstValue("X-Vellum-Residency-Pinned-Region").orElse(null),
                    "the 451 did not say where the tenant's data belongs, which is the address a caller is "
                            + "supposed to retry at");
            assertEquals("eu-west", resp.headers().firstValue("X-Vellum-Residency-Node-Region").orElse(null),
                    "the 451 did not say which region refused, so a caller cannot tell a misrouted request "
                            + "from a fleet that has lost its own pin");

            // On a launched node rather than a stubbed exchange, and on a refusal rather than a success,
            // because this is the response the header is for: the id in the operator's logs for the request
            // that was turned away. It was in the CORS expose list and in every JS error's correlationId
            // field long before any server sent one.
            assertTrue(resp.headers().firstValue("X-Correlation-Id").orElse("").length() > 8,
                    "the refusal carried no correlation id, so an operator asked 'which request was this' "
                            + "has nothing to grep for and the caller has nothing to quote");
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

    /**
     * <b>The refusal reaches a Java caller as {@link ResidencyViolationException}, carrying the server's
     * wording.</b>
     *
     * <h2>What the type buys that the status did not</h2>
     *
     * A caller whose remedy is "retry against the right fleet" has to distinguish this from a credential
     * failure, and it can only do that by catching something. Before the mapping it caught
     * {@code TransportException} — the same type a 500 or an unparseable body produces — and the only way to
     * tell them apart was to match text inside the message, which is how a client ends up depending on a
     * sentence nobody meant as an interface.
     *
     * <p>Two assertions, because the type alone is not the whole remedy. The message has to survive the
     * mapping: it names the tenant, the region it is pinned to, and the region it was reached from, and those
     * three are what a caller needs to choose where to go instead. A typed exception with the status line as
     * its message would satisfy the first assertion and strand the caller exactly as before.
     *
     * <p>The sibling assertion is also what keeps the two claims separate: {@code AccessDeniedException} must
     * <em>not</em> be what arrives, because 403 and 451 answer different questions and the client maps them
     * from different statuses.
     */
    @Test
    void aRefusedReadReachesTheCallerAsATypedResidencyViolation() throws Exception {
        String url = store("residency-typed");
        shareOnAnUnpinnedNode(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", "default=us-east")), datasource(url))) {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
            client.login("admin", "secret");

            ResidencyViolationException refused = assertThrows(ResidencyViolationException.class,
                    () -> client.checkout(PROJECT, Branch.DEFAULT),
                    "a 451 reached a Java caller as something other than ResidencyViolationException. If it is "
                            + "a TransportException the client has no case for the status and the caller is "
                            + "back to matching message text; if it is AccessDeniedException the client is "
                            + "treating a jurisdictional refusal as a credential failure, which inverts the "
                            + "remedy -- retry elsewhere becomes re-authenticate");

            assertTrue(refused.getMessage().contains("default")
                            && refused.getMessage().contains("us-east")
                            && refused.getMessage().contains("eu-west"),
                    "the type arrived and the server's wording did not, so the caller knows it was refused on "
                            + "jurisdictional grounds and not which tenant, where its data belongs, or where "
                            + "this node is -- the three things needed to pick another fleet. Message: "
                            + refused.getMessage());

            assertEquals("default", refused.tenant(),
                    "the refusal reached the caller without X-Vellum-Residency-Tenant, so routing means "
                            + "parsing the message -- which is what the headers were added to stop");
            assertEquals("us-east", refused.pinnedRegion(),
                    "the pinned region is the address a caller retries at, and it arrived empty");
            assertEquals("eu-west", refused.nodeRegion(),
                    "the node's own region is how a caller tells 'I asked the wrong fleet' from 'this fleet "
                            + "lost its pin', and it arrived empty");
        }
    }

    /**
     * <b>A 451 with no residency headers still produces the typed exception.</b>
     *
     * <h2>Why this is a test and not an assumption</h2>
     *
     * The fields are read from response headers, so a server that predates them sends none — and a client that
     * required them would turn an old node's correct refusal into a crash while parsing the refusal. The
     * neighbours make exactly this allowance: {@code X-Vellum-Conflict} absent falls back to
     * {@code CommitRejectedException}, {@code X-Vellum-Unavailable} absent to {@code NodeDrainingException}.
     *
     * <p>Driven through the client's own mapping against a stub that answers 451 with a body and no headers,
     * because a launched node always sends them now: the condition under test is a server this node's code
     * cannot be made to be.
     */
    @Test
    void aResidencyRefusalWithoutHeadersStillArrivesTyped() throws Exception {
        com.sun.net.httpserver.HttpServer stub =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        stub.createContext("/", exchange -> {
            byte[] body = ("{\"error\":\"tenant 'acme' is pinned to region 'us-east' but was accessed from "
                    + "'eu-west'\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(451, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        stub.start();
        try {
            RepositoryHttpClient client = new RepositoryHttpClient(
                    URI.create("http://localhost:" + stub.getAddress().getPort()), HttpClient.newHttpClient());

            ResidencyViolationException refused = assertThrows(ResidencyViolationException.class,
                    () -> client.checkout(PROJECT, Branch.DEFAULT),
                    "a 451 carrying no residency headers did not map to the typed exception, so a client "
                            + "talking to a server older than the headers loses the type it had before them");
            assertTrue(refused.getMessage().contains("us-east"),
                    "the server's wording is the fallback copy of the three facts and it did not survive: "
                            + refused.getMessage());
            assertNull(refused.tenant(),
                    "a header the server never sent came back non-null, so the client is inventing a value "
                            + "rather than reporting absence");
        } finally {
            stub.stop(0);
        }
    }

    /**
     * <b>A mistyped pin fails the boot instead of vanishing.</b> This is a defect found while writing the tests
     * above, and fixed rather than filed: {@code parsePairs} kept only entries containing an {@code =} and
     * dropped the rest without a word, so {@code default us-east} — a missing character — produced a node that
     * pinned nothing. An unpinned tenant is <em>servable anywhere</em> by design, so the dropped entry does not
     * fail closed; it leaves the operator's jurisdiction unenforced and the startup banner still announcing a
     * region.
     *
     * <p>The refusal is asserted by the message naming both the key and the offending entry, because a boot
     * that fails for some other reason would satisfy an exception-type assertion on its own.
     */
    @Test
    void aMistypedPinFailsTheBootRatherThanBeingDropped() throws Exception {
        String url = store("residency-mistyped");
        shareOnAnUnpinnedNode(url);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ServerLauncher.launch(config(url, Map.of(
                        "VELLUM_GOVERNANCE_REGION", "eu-west",
                        "VELLUM_GOVERNANCE_TENANT_REGIONS", "default us-east")), datasource(url)),
                "a tenant-regions entry with no '=' was accepted, so the pin silently does not exist and this "
                        + "node serves a tenant it was configured to refuse");
        assertTrue(refused.getMessage().contains("vellum.governance.tenant-regions")
                        && refused.getMessage().contains("default us-east"),
                "the boot failed without naming the key and the entry, which is the whole value of failing: "
                        + refused.getMessage());
    }

    /** The same refusal for the other mapping, whose silent drop also decides which tenant's key encrypts. */
    @Test
    void aMistypedProjectMappingFailsTheBoot() {
        String url = store("tenants-mistyped");

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> ServerLauncher.launch(config(url, Map.of(
                        "VELLUM_GOVERNANCE_PROJECT_TENANTS", "euCoProject:acme")), datasource(url)),
                "a project-tenants entry using ':' instead of '=' was accepted, so the project falls to the "
                        + "default tenant -- which decides both which residency pin applies and, since the "
                        + "launcher passes one resolver to both, which tenant's key encrypts it");
        assertTrue(refused.getMessage().contains("vellum.governance.project-tenants"),
                "the boot failed without naming the key: " + refused.getMessage());
    }

    /**
     * The control on the refusal: stray commas are still accepted and the pins around them still apply. An
     * over-strict parser would turn a config file with a doubled comma into a node that will not start, which
     * is a worse failure than the one being fixed and the reason an empty entry is skipped rather than refused.
     *
     * <h2>Which stray comma, and why this value rather than the obvious one</h2>
     *
     * The first version of this control used a <b>trailing</b> comma and was vacuous: {@code String.split}
     * discards trailing empty fields, so {@code "default=us-east,"} arrives at the loop as a single entry and
     * the blank-skip is never reached. It passed with the skip removed — found by injecting an over-strict
     * parser, which should have reddened exactly this test and reddened nothing. A <b>leading</b> or
     * <b>doubled</b> comma is the case that actually produces an empty field, so the value here carries both,
     * and the trailing one is left on the end as the form an operator is most likely to write.
     */
    @Test
    void strayCommasAreStillToleratedAndThePinsAroundThemApply() throws Exception {
        String url = store("residency-commas");
        shareOnAnUnpinnedNode(url);

        try (ServerLauncher.Node node = ServerLauncher.launch(config(url, Map.of(
                "VELLUM_GOVERNANCE_REGION", "eu-west",
                "VELLUM_GOVERNANCE_TENANT_REGIONS", ",default=us-east,,")), datasource(url))) {
            assertEquals(451, checkout(node, PROJECT).statusCode(),
                    "stray commas either stopped the node booting or cost the pin between them -- the parser "
                            + "is refusing punctuation that carries no mapping and never did");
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
     * A checkout over the real request path, read as a raw status.
     *
     * <p>This used to say the status was the <em>only</em> place the server's distinction survived, because
     * {@code RepositoryHttpClient} had no case for 451 and collapsed it into a generic
     * {@code TransportException}. It does now — see
     * {@link #aRefusedReadReachesTheCallerAsATypedResidencyViolation}. The raw read stays, because the status
     * and the type are two claims: the type is what a caller can catch, and the number is what the server
     * chose on the wire. A client mapping 451 to the right exception while the server answered 403 would
     * satisfy the typed assertion and lose the thing 451 was picked for.</p>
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
