package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.launch.ServerLauncher;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.transport.hessian.HessianPaths;
import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.client.SnapshotStreamClient;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * The Hessian port enforces the same guard the JSON ports do — it fronts {@code SecuredRepositoryService}, not
 * the raw service underneath it.
 *
 * <p>It used not to. The launcher handed the transport {@code repositoryService} where the JSON ports get
 * {@code secured}: one identifier's difference, and the port became an unauthenticated write path into every
 * project on the node. Nothing failed, because nothing asked. The suite's only end-to-end exercise of the port
 * committed and read without ever logging in, and passed <em>because</em> the guard was absent — the test that
 * would have caught the hole was, read literally, a test that the hole was there.
 *
 * <p>So each case here is a refusal with its own reason, and every refusal is paired with the call that must
 * still succeed. A port that refused everything — misconfigured, unreachable, broken by the guard rather than
 * guarded by it — would satisfy the refusals alone and satisfy nothing here.
 *
 * @see com.humanfactor.emf.repository.it.launch.ServerLauncherTest the port's other half — bind, TLS, sharing
 */
class HessianPortAuthorizationTest {

    private static final LogMessage LOG = new LogMessage("admin", Instant.EPOCH, "seed");

    // ---- authentication: no session, no service --------------------------------

    @Test
    void everyRpcCallIsRefusedWithoutASession() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VersionId v0 = seed(node);
            HessianRpcClient anonymous = rpc(node); // never told a session

            assertThrows(AuthenticationException.class, () -> anonymous.headOf("lib", Branch.DEFAULT));
            assertThrows(AuthenticationException.class, () -> anonymous.acquireLock("lib", "mallory"));
            assertThrows(AuthenticationException.class, () -> anonymous.getChanges("lib", v0, v0));
            assertThrows(AuthenticationException.class,
                    () -> anonymous.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "mallory"));

            // The refusals are refusals, not a broken port: the same client, given a session, is served.
            assertEquals(v0, anonymous.useSession(login(node, "admin", "admin")).headOf("lib", Branch.DEFAULT));
        }
    }

    /**
     * The checkout route is the one that hands out a whole project in a single response, and it is a different
     * servlet from the RPC one — so it needs its own proof, not an inference from the RPC route being guarded.
     */
    @Test
    void theCheckoutStreamIsRefusedWithoutASession() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VersionId v0 = seed(node);

            // AuthenticationException, not a status-bearing transport error: the stream route reports an
            // unauthenticated caller as the RPC routes and the JSON client do, so a caller can act on it (and a
            // client can refresh its session) rather than parsing a number out of a message.
            SnapshotStreamClient anonymous = checkout(node);
            assertThrows(AuthenticationException.class, () -> anonymous.checkout("lib", Branch.DEFAULT),
                    "an unauthenticated checkout must be refused as unauthenticated");

            CheckoutResult served = anonymous.useSession(login(node, "admin", "admin"))
                    .checkout("lib", Branch.DEFAULT);
            assertEquals(v0, served.version());
            assertEquals("Book", served.project().element(ModelElementId.fromString("b0")).type());
        }
    }

    /** A session is not a grant: a real, live login still gets no more than its ACL allows. */
    @Test
    void anAuthenticatedCallerWithoutAGrantIsRefused() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VersionId v0 = seed(node); // admin shares, and is the only one granted on it

            HessianRpcClient mallory = rpc(node).useSession(login(node, "mallory", "pw"));
            assertThrows(AccessDeniedException.class, () -> mallory.headOf("lib", Branch.DEFAULT));
            assertThrows(AccessDeniedException.class,
                    () -> mallory.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "mallory"));

            // Granted READ on the JSON port, the same Hessian client is served — and still refused the write.
            RepositoryHttpClient owner = json(node);
            owner.login("admin", "admin");
            owner.grantRole("lib", "mallory", Role.READER);

            assertEquals(v0, mallory.headOf("lib", Branch.DEFAULT));
            assertThrows(AccessDeniedException.class,
                    () -> mallory.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "mallory"));
        }
    }

    /**
     * ...and the checkout stream refuses that caller too — as a denial, not as a missing project.
     *
     * <p>Its own case rather than a line inside the RPC one, because the two refusals are produced by entirely
     * different code. The RPC route lets {@code AccessDeniedException} travel back as a Hessian fault and the
     * client rethrows the type it arrived as; this route has to <em>catch</em> the exception, choose a status for
     * it, and have the client reconstruct the type from that status. Three places to lose it, none of them shared
     * with the route that was already tested.
     *
     * <p>What is at stake is 403 against 404. {@code serve} catches {@code RuntimeException} and answers "no such
     * project" — the right answer for a bad id, the wrong one for a real project the caller may not read, and the
     * difference is exactly what a client acts on: a denial is a grant to go and ask for, a 404 is a name to go
     * and check. Folded together, a reader without a grant is sent hunting for a project sitting right there.
     */
    @Test
    void theCheckoutStreamRefusesAnAuthenticatedCallerWithoutAGrant() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VersionId v0 = seed(node); // admin shares, and is the only one granted on it

            SnapshotStreamClient mallory = checkout(node).useSession(login(node, "mallory", "pw"));
            assertThrows(AccessDeniedException.class, () -> mallory.checkout("lib", Branch.DEFAULT),
                    "a checkout by an authenticated caller with no grant must be refused as a denial");

            // Granted READ on the JSON port, the same stream client is served — so what refused it above was the
            // ACL, not a route that refuses everybody.
            RepositoryHttpClient owner = json(node);
            owner.login("admin", "admin");
            owner.grantRole("lib", "mallory", Role.READER);

            assertEquals(v0, mallory.checkout("lib", Branch.DEFAULT).version());
        }
    }

    /**
     * {@code RepositoryEndpoint} lets the caller name the commit author and lock owner, which over an
     * authenticated transport is advisory by contract. Advisory has to be enforced, or it is a way to act as
     * someone else with a valid session of your own — the interesting case is precisely a caller who <em>is</em>
     * authorized, so nothing else refuses them first.
     */
    @Test
    void theCallerSuppliedOwnerIsSupersededByTheSessionPrincipal() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            seed(node);
            HessianRpcClient admin = rpc(node).useSession(login(node, "admin", "admin"));

            LockToken token = admin.acquireLock("lib", "mallory"); // asks to hold it as someone else
            assertEquals("admin", token.owner(), "the lock is owned by the session principal, not the argument");
            admin.releaseLock("lib", token);
        }
    }

    /** The whole point of the port, still working: an authorized caller drives it and the JSON port agrees. */
    @Test
    void anAuthorizedCallerIsServedTheSameRepositoryTheJsonPortServes() {
        try (ServerLauncher.Node node = ServerLauncher.launch(node())) {
            VersionId v0 = seed(node);
            String session = login(node, "admin", "admin");

            HessianRpcClient admin = rpc(node).useSession(session);
            assertEquals(v0, admin.headOf("lib", Branch.DEFAULT));
            Version v1 = admin.commit("lib", Branch.DEFAULT, v0, book("x9"), LOG, "admin");
            assertNotEquals(v0, v1.id());

            RepositoryHttpClient json = json(node);
            json.login("admin", "admin");
            assertEquals(v1.id(), json.headOf("lib", Branch.DEFAULT),
                    "the commit taken over Hessian is the one the JSON port serves");

            // One session, every port: the value minted by the JSON port's login drove both wires here.
            assertEquals(v1.id(), checkout(node).useSession(session).checkout("lib", Branch.DEFAULT).version());
        }
    }

    // ---- helpers ---------------------------------------------------------------

    /** A standalone node with an ephemeral Hessian port beside the two (plaintext) JSON ports. */
    private static ServerLauncher.Config node() {
        return new ServerLauncher.Config(0, 0, 0, null, null, null,
                Map.of("admin", "admin", "mallory", "pw"), Set.of("admin"),
                ServerLauncher.Config.Auth.memory(),
                null, null, 5, 4, null, null, null, null, null, null, 10, null);
    }

    /** admin shares "lib" over the JSON port, taking the owner grant with it. */
    private static VersionId seed(ServerLauncher.Node node) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        RepositoryHttpClient json = json(node);
        json.login("admin", "admin");
        return json.share("lib", project, LOG);
    }

    private static String login(ServerLauncher.Node node, String user, String password) {
        return json(node).login(user, password);
    }

    private static RepositoryHttpClient json(ServerLauncher.Node node) {
        return new RepositoryHttpClient(
                URI.create("http://localhost:" + node.repositoryPort()), HttpClient.newHttpClient());
    }

    private static HessianRpcClient rpc(ServerLauncher.Node node) {
        return new HessianRpcClient(
                URI.create("http://localhost:" + node.hessianPort() + HessianPaths.RPC_PATH));
    }

    private static SnapshotStreamClient checkout(ServerLauncher.Node node) {
        return new SnapshotStreamClient(
                URI.create("http://localhost:" + node.hessianPort() + HessianPaths.CHECKOUT_PATH));
    }

    private static ChangePackage book(String id) {
        List<AbstractOperation> ops = List.of(new CreateDeleteOperation(
                ModelElement.create(ModelElementId.fromString(id), "Book"), false));
        return new ChangePackage(ops, LOG);
    }
}
