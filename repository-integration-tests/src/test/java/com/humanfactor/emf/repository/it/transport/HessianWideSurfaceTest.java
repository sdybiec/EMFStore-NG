package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.security.SessionId;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.VersionSummary;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The wider RPC surface: a client drives a project's whole life over the Hessian port — create it, branch, tag,
 * merge, read its history, grant and revoke access, and manage metamodels — without touching the JSON port
 * except to log in.
 *
 * <p>Every call here is a round trip against a launched node rather than a unit test of a stub, because the
 * failures this surface invites are all wire failures. Three of them were found by probing the encoder before
 * these interfaces were designed: {@code Optional} is not {@code Serializable} and is refused outright, a
 * {@code Set} is re-read as a list so a {@code Set}-typed return breaks at the client's cast, and a
 * {@code default} method is not dispatched at all. Signatures that would have hit any of those compile and read
 * perfectly well; only traffic tells you.
 */
class HessianWideSurfaceTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");
    private static final ModelElementId WRITER_A = ModelElementId.fromString("w1");
    private static final ModelElementId WRITER_B = ModelElementId.fromString("w2");
    private static final byte[] ECORE = "<ecore:EPackage nsURI='http://vellum/lib'/>".getBytes(StandardCharsets.UTF_8);

    /** The whole project lifecycle, over Hessian, with the JSON port used only to authenticate. */
    @Test
    void aProjectsLifecycleIsDrivableEntirelyOverHessian() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient vellum = client(node).useSession(login(node, "admin", "admin"));

            // Create it — the initial model travels as a graph, not a stream.
            Version root = vellum.projects().share("lib", library(), LOG, null, null, null);
            assertEquals(List.of("lib"), vellum.projects().listProjects());

            // Branch and tag it.
            Branch feature = vellum.projects().createBranch("lib", root.id(), "feature");
            assertEquals("feature", feature.name());
            assertTrue(vellum.projects().branches("lib").stream().anyMatch(b -> b.name().equals("feature")),
                    "the new branch is listed");

            vellum.projects().tag("lib", root.id(), "v1.0");
            assertEquals(Map.of("v1.0", root.id()), vellum.projects().tags("lib"));

            // Commit on the branch through the sync surface, then merge it back through the management one.
            Version onFeature = vellum.sync().commit("lib", "feature", root.id(),
                    changes("title", "EMF"), LOG, null);
            Version merged = vellum.projects().commitMerge("lib", Branch.DEFAULT, root.id(), onFeature.id(),
                    changes("subtitle", "merged"), LOG);
            assertEquals(merged.id(), vellum.sync().headOf("lib", Branch.DEFAULT));

            // History reads back as summaries, oldest first — ids, authors and the parent topology, without the
            // change packages and snapshots a Version would have dragged onto the wire for a listing.
            List<VersionSummary> history = vellum.projects().history("lib", Branch.DEFAULT);
            assertEquals(List.of(root.id(), merged.id()), history.stream().map(VersionSummary::id).toList());
            assertEquals(merged.id(), history.get(1).id());
            assertEquals(root.id(), history.get(1).previous(), "the summary carries the parent topology");
            assertEquals(onFeature.id(), history.get(1).mergedFrom(), "...and the merge's second parent");
            assertEquals(LOG.author(), history.get(1).author(), "...and the log message's author");

            assertTrue(vellum.projects().removeTag("lib", "v1.0"));
            assertFalse(vellum.projects().removeTag("lib", "v1.0"), "removing it twice reports nothing removed");

            // And the checkout stream still bootstraps a baseline from the same client and session.
            CheckoutResult baseline = vellum.checkout("lib");
            assertEquals(merged.id(), baseline.version());
        }
    }

    /**
     * Grants are real ACL changes, not a read-only view of them: the role handed out over Hessian is the one the
     * guard then enforces — checked by watching the grantee's access change either side of it.
     */
    @Test
    void grantsMadeOverHessianAreTheGrantsTheGuardEnforces() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient owner = client(node).useSession(login(node, "admin", "admin"));
            Version root = owner.projects().share("lib", library(), LOG, null, null, null);

            VellumHessianClient mallory = client(node).useSession(login(node, "mallory", "pw"));
            assertThrows(AccessDeniedException.class, () -> mallory.sync().headOf("lib", Branch.DEFAULT),
                    "no grant, no access — before anything is granted");

            owner.projects().grantRole("lib", "mallory", Role.READER);
            assertEquals(Map.of("admin", Role.ADMIN, "mallory", Role.READER), owner.projects().listGrants("lib"),
                    "the enum survives the wire inside a map, and the grant is recorded");
            assertEquals(root.id(), mallory.sync().headOf("lib", Branch.DEFAULT), "READER can now read");
            assertThrows(AccessDeniedException.class,
                    () -> mallory.sync().commit("lib", Branch.DEFAULT, root.id(), changes("t", "x"), LOG, null),
                    "READER still cannot write");

            owner.projects().revokeRole("lib", "mallory");
            assertThrows(AccessDeniedException.class, () -> mallory.sync().headOf("lib", Branch.DEFAULT),
                    "revoking over Hessian takes the access away again");
        }
    }

    /**
     * Metamodels and the catalog, including the two answers that cannot be an {@code Optional} on this wire.
     * A null for "not recorded" is the design; that it arrives as a null rather than an encoder failure is the
     * thing worth checking, since the service layer's own return type is an {@code Optional}.
     */
    @Test
    void metamodelsAndTheCatalogRoundTripIncludingTheAbsentCases() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient vellum = client(node).useSession(login(node, "admin", "admin"));
            vellum.projects().share("lib", library(), LOG, null, null, null);

            assertNull(vellum.metamodels().metamodelOf("lib"), "a project that records none answers null");
            assertNull(vellum.metamodels().downloadMetamodel("lib"));

            vellum.metamodels().uploadMetamodel("lib", ECORE);
            assertArrayEquals(ECORE, vellum.metamodels().downloadMetamodel("lib"));
            assertNull(vellum.metamodels().metamodelOf("lib"),
                    "content and id are separate facts: uploading Ecore does not declare a metamodel id");

            // The id is declared when the project is shared — the other half of the same distinction.
            vellum.projects().share("atlas", library(), LOG, "http://vellum/lib", "application/xmi", null);
            assertEquals("http://vellum/lib", vellum.metamodels().metamodelOf("atlas"));
            assertEquals("application/xmi", vellum.metamodels().contentTypeOf("atlas"));
            assertNull(vellum.metamodels().downloadMetamodel("atlas"), "...and it uploads no content");

            String hash = vellum.metamodels().putCatalogMetamodel("http://vellum/lib", ECORE);
            assertNotNull(hash);
            assertArrayEquals(ECORE, vellum.metamodels().catalogMetamodel("http://vellum/lib"));
            assertEquals(hash, vellum.metamodels().catalogMetamodelHash("http://vellum/lib"));
            // Declared List, not Set — a Set is re-read as a list and would fail at the cast, not at the value.
            assertEquals(List.of("http://vellum/lib"), vellum.metamodels().catalogNsUris());
            assertNull(vellum.metamodels().catalogMetamodel("http://vellum/absent"));
        }
    }

    /**
     * The catalog's append-only rule, and its operator override, over the binary wire.
     *
     * <p>Both halves were added in-process and neither had crossed this port. That matters more here than it
     * looks: the rule refuses with {@code AccessDeniedException}, and over Hessian that is a
     * <b>type-reconstruction</b> path — the exception has to travel as a fault and arrive as its own type, or a
     * caller cannot tell "publish under a new namespace" from "the port is broken". The mechanism is proven for
     * other denials; this refusal is new and was not.
     *
     * <p>The override is the sharper half. {@code withCatalogOperators} is wired from {@code config.operators()}
     * — {@code CompositionSurfaceTest} forced that, having caught it unwired — but "the builder is called" and
     * "an operator can actually repoint a namespace on a launched node" are different claims, and only the first
     * was checked. This node's operator set is {@code {admin}}, so mallory and admin are the two sides of it.
     */
    @Test
    void theCatalogsAppendOnlyRuleAndItsOperatorOverrideBothCrossTheWire() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient mallory = client(node).useSession(login(node, "mallory", "pw"));
            byte[] revised = "<ecore:EPackage nsURI='http://vellum/lib' v='2'/>".getBytes(StandardCharsets.UTF_8);

            String first = mallory.metamodels().putCatalogMetamodel("http://vellum/lib", ECORE);
            assertEquals(first, mallory.metamodels().putCatalogMetamodel("http://vellum/lib", ECORE),
                    "republishing identical bytes must stay idempotent across the wire, not be refused");

            AccessDeniedException denied = assertThrows(AccessDeniedException.class,
                    () -> mallory.metamodels().putCatalogMetamodel("http://vellum/lib", revised),
                    "a repoint by a non-operator must arrive as a denial, not as a generic transport failure");
            assertTrue(denied.getMessage().contains("append-only"),
                    "the reason has to survive the wire too, or the caller cannot act on it: " + denied.getMessage());
            assertArrayEquals(ECORE, mallory.metamodels().catalogMetamodel("http://vellum/lib"),
                    "the refused repoint must have moved nothing");

            // admin is this node's operator, so the correction path exists — and is reachable from here.
            VellumHessianClient operator = client(node).useSession(login(node, "admin", "admin"));
            operator.metamodels().putCatalogMetamodel("http://vellum/lib", revised);
            assertArrayEquals(revised, mallory.metamodels().catalogMetamodel("http://vellum/lib"),
                    "an operator override that does not reach a launched node is not an override");
        }
    }

    /**
     * A project's history exports and re-imports over the binary wire, ACL and all.
     *
     * <p>This surface was kept off the port on the ground that a bulk byte transfer belongs on a streaming route
     * rather than in a buffered RPC return value. It was filed as a decision and was a debt: no streaming route
     * exists on either port — the JSON one base64-wraps the bundle in a JSON body — and the service materialises
     * it whole regardless, so nothing incremental was available to move to.
     *
     * <p>Hessian is in fact the better wire for it. A {@code byte[]} travels as native chunked binary here, where
     * the JSON route base64-encodes it: about a third smaller, with no encode/decode at either end. The
     * round trip is asserted on the <em>bytes</em> and then on the <em>project</em>, because a bundle that
     * survives the wire and does not re-materialise would satisfy the first alone.
     */
    @Test
    void aProjectsHistoryExportsAndReimportsOverHessian() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient vellum = client(node).useSession(login(node, "admin", "admin"));
            VersionId v0 = vellum.projects().share("lib", library(), LOG, null, null, null).id();
            Version v1 = vellum.sync().commit("lib", Branch.DEFAULT, v0, changes("title", "Dune"), LOG, "admin");

            byte[] bundle = vellum.projects().exportHistory("lib");
            assertNotNull(bundle);
            assertTrue(bundle.length > 0, "an exported history must carry the version graph, not nothing");

            vellum.projects().importHistory("lib-copy", bundle);

            assertEquals(v1.id(), vellum.sync().headOf("lib-copy", Branch.DEFAULT),
                    "the re-materialised project must stand at the same head as the one it was exported from");
            assertEquals("Dune", vellum.checkout("lib-copy").project()
                    .element(ModelElementId.fromString("b0")).attributes().get("title"),
                    "...and carry the committed edit, so the bundle re-materialised rather than merely arriving");
        }
    }

    /**
     * A caller with no grant cannot export a project's history — the guard is the same one, reached the same way.
     *
     * <p>Worth its own case because {@code exportHistory} is ADMINISTER-gated where most of this surface is not:
     * it extracts the entire version graph, which is every edit anyone ever made. A READ grant must not be enough.
     */
    @Test
    void exportingAHistoryNeedsMoreThanAReadGrant() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient owner = client(node).useSession(login(node, "admin", "admin"));
            owner.projects().share("lib", library(), LOG, null, null, null);
            owner.projects().grantRole("lib", "mallory", Role.READER);

            VellumHessianClient mallory = client(node).useSession(login(node, "mallory", "pw"));
            assertNotNull(mallory.sync().headOf("lib", Branch.DEFAULT), "a reader can read");
            assertThrows(AccessDeniedException.class, () -> mallory.projects().exportHistory("lib"),
                    "a reader must not be able to extract the whole version graph");
        }
    }

    /**
     * The new routes are guarded like the first one. Worth its own case because each route is a separate mount
     * with its own skeleton, so "the port is guarded" is a claim about every mount and not about the port.
     */
    @Test
    void theWiderRoutesRefuseAnUnauthenticatedCaller() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VellumHessianClient owner = client(node).useSession(login(node, "admin", "admin"));
            owner.projects().share("lib", library(), LOG, null, null, null);

            VellumHessianClient anonymous = client(node); // never told a session
            assertThrows(AuthenticationException.class, () -> anonymous.projects().listProjects());
            assertThrows(AuthenticationException.class, () -> anonymous.projects().branches("lib"));
            assertThrows(AuthenticationException.class, () -> anonymous.projects().grantRole(
                    "lib", "mallory", Role.ADMIN));
            assertThrows(AuthenticationException.class, () -> anonymous.metamodels().catalogNsUris());
            assertThrows(AuthenticationException.class, () -> anonymous.metamodels().downloadMetamodel("lib"));

            // ...and the same client, given a session, is served — so these are refusals, not broken mounts.
            assertEquals(List.of("lib"),
                    anonymous.useSession(login(node, "admin", "admin")).projects().listProjects());
        }
    }

    // ---- helpers ---------------------------------------------------------------

    /**
     * The containment policy crosses the <b>binary</b> wire too, and the server then checks against it.
     *
     * <h2>Why this is asserted over Hessian rather than inferred from the JSON test</h2>
     * The two transports add the field by different mechanisms, so one passing says nothing about the other.
     * JSON carries an optional key on a map, which an older peer simply ignores. Hessian dispatches by method
     * name over a typed interface, where an overload is silently <em>not</em> dispatched — the failure that once
     * dropped the sync contract's idempotency token on this very wire — so the single signature was widened
     * instead. A widened signature compiles on both sides whether or not the value survives the round trip,
     * which is exactly what a compile cannot check and this can.
     *
     * <h2>Why it asserts a found cycle rather than a stored string</h2>
     * The stored string is a means; the point is that the server can now SEE something it could not see before.
     * Nothing is configured on this node, so the two-actor cycle is findable only if the policy the client
     * published over Hessian is what the checks are running against. Reading the value back would pass just as
     * happily against a server that stored it and never used it.
     */
    @Test
    void aContainmentPolicyPublishedOverHessianIsWhatTheServerChecksAgainst() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            String session = login(node, "admin", "admin");
            VellumHessianClient vellum = client(node).useSession(session);

            // Shared over the binary wire, publishing the policy; the node itself declares nothing.
            vellum.projects().share("declared", library(), LOG, null, null, "owns");
            vellum.projects().share("silent", library(), LOG, null, null, null);

            for (String project : List.of("declared", "silent")) {
                seedTwoNodes(vellum, project);
                commitCycleHalf(vellum, project, WRITER_A, WRITER_B);
                commitCycleHalf(vellum, project, WRITER_B, WRITER_A);
            }

            SessionId sid = new SessionId(session);
            assertFalse(node.admin().softConflicts(sid, "declared").isEmpty(),
                    "the policy published over Hessian is what lets the containment checks walk edges at all; "
                            + "nothing is configured on this node, so an empty result means the value did not "
                            + "survive the binary wire");
            assertTrue(node.admin().softConflicts(sid, "silent").isEmpty(),
                    "and the project that published nothing stays unchecked, or this would pass against a "
                            + "server that ignored the published value and checked everything the same way");
        }
    }

    /** The two elements the cycle is built from; the shared seed holds only {@code b0}. */
    private static void seedTwoNodes(VellumHessianClient vellum, String project) {
        VersionId base = vellum.projects().branches(project).get(0).head();
        vellum.sync().commit(project, Branch.DEFAULT, base,
                new ChangePackage(List.of(new CreateDeleteOperation(
                        List.of(ModelElement.create(WRITER_A, "Writer"), ModelElement.create(WRITER_B, "Writer")),
                        false)), LOG), LOG, null);
    }

    /** One half of a containment cycle: {@code owner} takes {@code child} into its {@code owns} feature. */
    private static void commitCycleHalf(VellumHessianClient vellum, String project,
                                        ModelElementId owner, ModelElementId child) {
        VersionId base = vellum.projects().branches(project).get(0).head();
        vellum.sync().commit(project, Branch.DEFAULT, base,
                new ChangePackage(List.of(
                        new MultiReferenceOperation(owner, "owns", true, 0, List.of(child))), LOG), LOG, null);
    }

    private static ServerLauncher.Config node() {
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin", "mallory", "pw"), Set.of("admin"),
                ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
    }

    private static VellumHessianClient client(ServerLauncher.Node node) {
        return new VellumHessianClient(URI.create("http://localhost:" + node.hessianPort()));
    }

    private static String login(ServerLauncher.Node node, String user, String password) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient())
                .login(user, password);
    }

    private static InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return project;
    }

    private static ChangePackage changes(String attribute, String value) {
        List<AbstractOperation> ops = List.of(
                new AttributeOperation(ModelElementId.fromString("b0"), attribute, null, value));
        return new ChangePackage(ops, LOG);
    }
}
