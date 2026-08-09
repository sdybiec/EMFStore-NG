package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.transport.Tls;

import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Streaming checkout of large snapshots (spec §3.2): the project is transferred as NDJSON (a
 * header line, then one model element per line) over a chunked response, so a large checkout is
 * never buffered as one JSON string/tree. Verified result-identical to a buffered checkout,
 * carrying a large project, working for a specific version, and mapping errors cleanly through
 * the streaming path.
 */
class SnapshotStreamingTest {

    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositoryHttpClient loggedInClient(String user) {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login(user, "pw");
        return c;
    }

    /** A project with {@code n} distinct elements, each carrying a name attribute. */
    private InMemoryProject projectOf(int n) {
        InMemoryProject p = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            ModelElement e = ModelElement.create(ModelElementId.fromString("e" + i), "Node");
            e.setAttribute("name", "n" + i);
            p.addElement(e);
        }
        return p;
    }

    @Test
    void streamedCheckoutEqualsBufferedCheckout() {
        RepositoryHttpClient client = loggedInClient("alice");
        client.share("proj", projectOf(4), log);

        CheckoutResult buffered = client.checkout("proj", Branch.DEFAULT);
        CheckoutResult streamed = client.checkoutStream("proj", Branch.DEFAULT);

        assertEquals(buffered.version(), streamed.version());
        assertEquals(buffered.branch(), streamed.branch());
        assertEquals(buffered.project(), streamed.project()); // identical snapshot
    }

    @Test
    void largeSnapshotStreamsBackInFull() {
        RepositoryHttpClient client = loggedInClient("alice");
        InMemoryProject big = projectOf(5_000); // large: streamed element-by-element, never one body
        client.share("proj", big, log);

        CheckoutResult streamed = client.checkoutStream("proj", Branch.DEFAULT);
        assertEquals(big, streamed.project());
        assertEquals("n4999", streamed.project()
                .element(ModelElementId.fromString("e4999")).getAttribute("name"));
    }

    @Test
    void streamedCheckoutOfASpecificVersion() {
        RepositoryHttpClient client = loggedInClient("alice");
        VersionId v0 = client.share("proj", projectOf(2), log);
        ModelElementId e0 = ModelElementId.fromString("e0");
        client.commit("proj", Branch.DEFAULT, v0,
                new ChangePackage(List.of(new AttributeOperation(e0, "name", "n0", "renamed")), log), log);

        // v0 streams the original state; the later rename is not present at that version.
        CheckoutResult atV0 = client.checkoutVersionStream("proj", v0);
        assertEquals("n0", atV0.project().element(e0).getAttribute("name"));
    }

    @Test
    void streamedCheckoutMapsErrorsBeforeStreaming() {
        RepositoryHttpClient alice = loggedInClient("alice");
        alice.share("proj", projectOf(2), log);

        // bob is authenticated but not authorized: the failure happens before any bytes stream.
        RepositoryHttpClient bob = loggedInClient("bob");
        assertThrows(AccessDeniedException.class, () -> bob.checkoutStream("proj", Branch.DEFAULT));
    }
}
