package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.api.ValidationException;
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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Streaming commit of large change packages (spec §3.2): the package is transferred as NDJSON
 * (one header line, then one operation per line) so neither side buffers the whole thing as a
 * single JSON string/tree. Verified to produce results identical to a buffered commit, to carry
 * a genuinely large package, to auto-engage above the client threshold, and to enforce a
 * server-side operation cap.
 */
class StreamingCommitTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "bulk");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void setUp() throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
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

    private RepositoryHttpClient loggedInClient() {
        RepositoryHttpClient c = RepositoryHttpClient.https(baseUri, tls);
        c.login("alice", "pw");
        return c;
    }

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    /** {@code n} independent attribute operations on the (present) book element. */
    private List<AbstractOperation> manyOps(int n) {
        List<AbstractOperation> ops = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            ops.add(new AttributeOperation(book, "f" + i, null, "v" + i));
        }
        return ops;
    }

    @Test
    void streamedCommitMatchesBufferedResult() {
        RepositoryHttpClient client = loggedInClient();
        VersionId base = client.share("proj", bookProject(), log);

        List<AbstractOperation> ops = manyOps(5);
        VersionId v1 = client.commitStream("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, null);

        assertEquals(ops, client.getChanges("proj", base, v1)); // stored exactly as sent
        assertEquals("v0", client.checkout("proj", Branch.DEFAULT).project().element(book).getAttribute("f0"));
    }

    @Test
    void largeChangePackageStreamsAndRoundTrips() {
        RepositoryHttpClient client = loggedInClient();
        VersionId base = client.share("proj", bookProject(), log);

        List<AbstractOperation> ops = manyOps(5_000); // large: streamed line-by-line, never one big body
        VersionId v1 = client.commitStream("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log, null);

        List<AbstractOperation> wire = client.getChanges("proj", base, v1);
        assertEquals(5_000, wire.size());
        assertEquals(ops, wire);
    }

    @Test
    void commitAutoStreamsAboveTheThreshold() {
        RepositoryHttpClient client = loggedInClient().withStreamThreshold(2); // force streaming for >=2 ops
        VersionId base = client.share("proj", bookProject(), log);

        // Plain commit() with 3 ops now travels the streaming path; result is identical.
        List<AbstractOperation> ops = manyOps(3);
        VersionId v1 = client.commit("proj", Branch.DEFAULT, base, new ChangePackage(ops, log), log);
        assertEquals(ops, client.getChanges("proj", base, v1));
    }

    @Test
    void serverRejectsAnOverSizedStream() {
        server.maxStreamedOperations(3); // tiny cap for the test
        RepositoryHttpClient client = loggedInClient();
        VersionId base = client.share("proj", bookProject(), log);

        ChangePackage tooBig = new ChangePackage(manyOps(5), log);
        assertThrows(ValidationException.class,
                () -> client.commitStream("proj", Branch.DEFAULT, base, tooBig, log, null));

        // Rejected atomically: the head never advanced past the shared base.
        assertEquals(base, client.headOf("proj", Branch.DEFAULT));
    }
}
