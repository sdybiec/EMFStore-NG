package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.Tls;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.validate.ConformanceDryRun;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.validation.ConformancePolicy;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import javax.net.ssl.SSLContext;

/**
 * The conformance dry run <b>survives the wire</b> — §14.1's pre-flight asked by a real client over real sockets
 * (ADR 0019 slice 6).
 *
 * <h2>Why a round trip rather than only the service-level test</h2>
 * {@code ConformanceDryRunTest} pins what the verdict means. What it cannot pin is that the verdict <em>arrives</em>
 * — and the three fields it carries are exactly the kind a transport drops silently. This repository's most
 * expensive recurring defect is a capability that a wire quietly discards while every test stays green: the commit
 * idempotency token did it, and so did the declared metamodel id. A dry run is worse than most, because the shape
 * a dropped field degrades to is <b>reassuring</b>: lose {@code governed} and a client reads "ungoverned, nothing
 * to worry about"; lose {@code violations} and it reads "clean". Both are the answer a client wants to hear.
 *
 * <p>So each test below asserts a field that has to have crossed, in a direction where losing it would look like
 * success.
 */
class AConformanceDryRunOverHttpTest {

    private static final String PROJECT = "library";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private SSLContext tls;
    private RepositoryHttpServer server;
    private URI baseUri;
    private SessionManager sessions;

    /** Objects to a title starting with "bad", and names the feature so the wire has something to lose. */
    private static final com.humanfactor.emf.repository.validate.ModelValidator TITLES = project -> {
        ModelElement book = project.element(BOOK);
        Object title = book == null ? null : book.getAttribute("title");
        return title instanceof String s && s.startsWith("bad")
                ? List.of(Violation.feature("title-rule", BOOK.value(), "title", "a title must not start with 'bad'"))
                : List.of();
    };

    private static Project bookProject() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "fine");
        p.addElement(book);
        return p;
    }

    private static ChangePackage retitle(String from, String to) {
        return new ChangePackage(List.<AbstractOperation>of(
                new AttributeOperation(BOOK, "title", from, to)), LOG);
    }

    private void startWith(ConformancePolicy policy) throws Exception {
        tls = Tls.fromKeyStore(
                Path.of(getClass().getResource("/transport/vellum-test.p12").toURI()), "changeit".toCharArray());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("reader", "pw");
        sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider())
                .withConformance(id -> PROJECT.equals(id) ? Optional.of(TITLES) : Optional.empty())
                .withConformancePolicy(policy);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        SecuredRepositoryService secured = new SecuredRepositoryService(service, sessions, acl);
        server = new RepositoryHttpServer(secured, sessions, 0, tls).start();
        baseUri = URI.create("https://localhost:" + server.port());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @BeforeEach
    void defaultToRefusing() throws Exception {
        startWith(ConformancePolicy.REJECT_EVERY_WRITER);
    }

    private RepositoryHttpClient signedIn(String user) {
        RepositoryHttpClient client = RepositoryHttpClient.https(baseUri, tls);
        client.login(user, "pw");
        return client;
    }

    @Test
    void aViolationAndTheFeatureItIsAboutBothCrossTheWire() {
        RepositoryHttpClient client = signedIn("alice");
        VersionId base = client.share(PROJECT, bookProject(), LOG, "mm:1");

        ConformanceDryRun verdict = client.dryRunConformance(
                PROJECT, Branch.DEFAULT, base, retitle("fine", "bad title"), "alice");

        assertTrue(verdict.governed(), "a dropped `governed` reads as 'nothing to worry about', which is the "
                + "answer a client wants to hear -- so it is asserted rather than assumed");
        assertTrue(verdict.enforced(), "and a dropped `enforced` reads as 'it would be accepted anyway'");
        assertEquals(1, verdict.violations().size(), "a dropped violation list reads as 'clean': " + verdict);
        Violation only = verdict.violations().get(0);
        assertEquals("title-rule", only.code());
        assertEquals(BOOK.value(), only.elementId());
        assertEquals("title", only.feature(),
                "the feature has to arrive, or a client cannot put the message on the field being edited -- which "
                        + "is the whole reason for answering before the commit instead of after");
        assertTrue(only.message().contains("must not start with"));
        assertFalse(verdict.wouldBeAccepted());
    }

    @Test
    void andACleanChangeComesBackCleanRatherThanEmpty() {
        RepositoryHttpClient client = signedIn("alice");
        VersionId base = client.share(PROJECT, bookProject(), LOG, "mm:1");

        ConformanceDryRun verdict = client.dryRunConformance(
                PROJECT, Branch.DEFAULT, base, retitle("fine", "also fine"), "alice");

        assertTrue(verdict.governed(),
                "which is the field that distinguishes this from the ungoverned case below. Without it the two "
                        + "replies are identical, and one of them means nobody looked");
        assertTrue(verdict.violations().isEmpty());
        assertTrue(verdict.wouldBeAccepted());
    }

    @Test
    void anUngovernedProjectComesBackAsUngovernedRatherThanAsClean() {
        RepositoryHttpClient client = signedIn("alice");
        VersionId base = client.share("ungoverned-elsewhere", bookProject(), LOG, "mm:1");
        // A project the registry does not govern: the reply is the three-field shape with governed=false.
        ConformanceDryRun verdict = client.dryRunConformance(
                "ungoverned-elsewhere", Branch.DEFAULT, base, retitle("fine", "bad title"), "alice");

        assertFalse(verdict.governed(), "nothing governs it, so nothing checked it");
        assertTrue(verdict.violations().isEmpty());
        assertTrue(verdict.wouldBeAccepted(), "and nothing would refuse it");
    }

    @Test
    void itWritesNothingOnTheServerSide() {
        RepositoryHttpClient client = signedIn("alice");
        VersionId base = client.share(PROJECT, bookProject(), LOG, "mm:1");

        client.dryRunConformance(PROJECT, Branch.DEFAULT, base, retitle("fine", "bad title"), "alice");
        client.dryRunConformance(PROJECT, Branch.DEFAULT, base, retitle("fine", "ok"), "alice");

        assertEquals(base, client.headOf(PROJECT, Branch.DEFAULT),
                "two dry runs over the wire and the head has not moved -- the route is a question, not a write");
    }

    @Test
    void aReaderCannotAskBecauseItIsAQuestionOnlyAWriterCanActOn() {
        RepositoryHttpClient alice = signedIn("alice");
        VersionId base = alice.share(PROJECT, bookProject(), LOG, "mm:1");
        // Grant READ and nothing more, so the refusal is about WRITE rather than about the project being unknown.
        alice.grantRole(PROJECT, "reader", Role.READER);

        RepositoryHttpClient reader = signedIn("reader");
        assertThrows(AccessDeniedException.class,
                () -> reader.dryRunConformance(PROJECT, Branch.DEFAULT, base, retitle("fine", "bad"), "reader"),
                "a reader cannot act on the answer, and the verdict leaks the schema's opinion about a state the "
                        + "caller composed. It also costs a resolve, which is the expensive half of a commit with "
                        + "none of the accounting");
        assertEquals(base, reader.headOf(PROJECT, Branch.DEFAULT), "and READ still works, so the grant is real");
    }

    @Test
    void underTheFlaggingPostureTheSameWireSaysItWouldBeAcceptedAndRecorded() throws Exception {
        tearDown();
        startWith(ConformancePolicy.FLAG_EVERY_WRITER);
        RepositoryHttpClient client = signedIn("alice");
        VersionId base = client.share(PROJECT, bookProject(), LOG, "mm:1");

        ConformanceDryRun verdict = client.dryRunConformance(
                PROJECT, Branch.DEFAULT, base, retitle("fine", "bad title"), "alice");

        assertTrue(verdict.governed());
        assertFalse(verdict.enforced(), "FLAG does not refuse");
        assertEquals(1, verdict.violations().size());
        assertTrue(verdict.wouldBeAccepted(), "so the commit would land");
        assertTrue(verdict.wouldBeFlagged(),
                "and be recorded against this writer -- which the client should treat as its own failure even "
                        + "though the server will not");
    }
}
