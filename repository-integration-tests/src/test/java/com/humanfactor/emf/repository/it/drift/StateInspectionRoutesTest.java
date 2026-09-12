package com.humanfactor.emf.repository.it.drift;

import com.humanfactor.emf.repository.admin.AdminCli;
import com.humanfactor.emf.repository.admin.AdminControlApi;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.drift.DriftReport;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>The failure report's next step has to be a step somebody can take.</b>
 *
 * <p>{@link DriftReport#detail()} used to end, when the element comparison found nothing, by telling the reader to
 * "compare ProjectDigest.canonicalForm on both sides" — against a server that exposed no way to obtain its side of
 * that comparison. The advice was correct and unusable, which is the original EMFStore complaint (<i>a checksum
 * failed and nothing will tell me where</i>) surviving inside the feature built to answer it, in exactly the case
 * where the cheap explanation had already run out.
 *
 * <p>The message now names a concrete HTTP route and a concrete admin verb. That fixes it once; this test is what
 * keeps it fixed. <b>A message that names a route is a claim about the product, and it is the kind of claim that
 * rots silently</b> — rename the route or the CLI command and the message keeps printing, still confident, now
 * pointing at nothing. So the route and the verb are read <em>out of the message itself</em> and exercised, rather
 * than written down a second time here where they could drift apart together with nobody noticing.
 */
class StateInspectionRoutesTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b1");
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");

    private RepositoryHttpServer server;
    private RepositoryHttpClient client;
    private RepositoryService service;
    private VersionId head;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("mallory", "pw");
        SessionManager sessions = new SessionManager(users);
        service = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();

        client = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("alice", "pw");

        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "Dune");
        p.addElement(book);
        head = client.share("P", p, LOG);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    /** A report with no element-level differences — the branch whose advice had nowhere to go. */
    private String adviceGivenToTheOperator() {
        return new DriftReport("P", head, "sha256:aaa", "sha256:bbb", List.of()).detail();
    }

    /**
     * The HTTP route the message names is a route the server serves.
     *
     * <p>Driven by hand rather than through {@code client.canonicalForm(...)} on purpose: the typed client method
     * could be renamed in step with the message while the wire path silently stopped existing. What an operator
     * pastes into {@code curl} is the path, so the path is what gets exercised.
     */
    @Test
    void theRouteTheReportNamesIsOneTheServerAnswers() throws Exception {
        String advice = adviceGivenToTheOperator();
        Matcher m = Pattern.compile("GET (/projects/\\S+)").matcher(advice);
        assertTrue(m.find(), "the report no longer names an HTTP route to compare against:\n" + advice);
        String path = m.group(1);

        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + server.port() + path))
                .header(com.humanfactor.emf.repository.transport.TransportHeaders.SESSION, client.sessionId())
                .GET()
                .build();
        java.net.http.HttpResponse<String> response =
                HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode(),
                "the route the drift report tells operators to call answered " + response.statusCode()
                        + " — the report is naming a next step that does not exist:\n" + advice);
        assertTrue(response.body().contains("Dune"),
                "the named route answered without the model's content, so it cannot settle the comparison it is "
                        + "cited for: " + response.body());
    }

    /**
     * The route returns the <em>same definition</em> the digest is computed from.
     *
     * <p>Without this the endpoint could return a perfectly good canonical form of something else, and an operator
     * would diff two texts that were never supposed to match. A diagnostic that disagrees with the thing it is
     * diagnosing is worse than no diagnostic: it manufactures a difference and sends somebody to look for its
     * cause.
     */
    @Test
    void theCanonicalFormIsTheOneTheDigestWasComputedFrom() {
        String form = client.canonicalForm("P", head);
        assertEquals(client.stateDigest("P", head), ProjectDigest.PREFIX
                        + com.humanfactor.emf.repository.drift.Sha256.ofUtf8(form),
                "the canonical form the server hands out does not hash to the digest the server reports");
        assertEquals(ProjectDigest.canonicalForm(client.checkoutVersion("P", head).project()), form,
                "the server's canonical form differs from canonicalising its own checkout, so the two halves of "
                        + "the comparison an operator is told to make cannot agree even when nothing is wrong");
    }

    /**
     * The canonical form is the whole model, so it is gated exactly as hard as checking the model out.
     *
     * <p>A weaker gate here would make a diagnostic endpoint the widest read path in the system — the one way to
     * obtain a project you are not allowed to read.
     */
    @Test
    void theCanonicalFormIsGatedLikeACheckout() {
        RepositoryHttpClient mallory = new RepositoryHttpClient(
                URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        mallory.login("mallory", "pw");

        assertThrows(RuntimeException.class, () -> mallory.canonicalForm("P", head),
                "a caller who cannot check the project out obtained its full state as text");
    }

    /**
     * The admin verb the message names is a command the CLI actually has.
     *
     * <p>Parsed out of the message for the same reason as the route. The assertion is deliberately about the verb
     * being <em>recognised</em>, not about it succeeding: this test owns the claim "the message points somewhere
     * real", and {@code AdminCliTest} owns what the command does once it gets there.
     */
    @Test
    void theAdminVerbTheReportNamesIsOneTheCliHas() {
        String advice = adviceGivenToTheOperator();
        Matcher m = Pattern.compile("`(\\w[\\w-]*)[^`]*` in the admin CLI").matcher(advice);
        assertTrue(m.find(), "the report no longer names an admin command:\n" + advice);
        String verb = m.group(1);

        SessionManager sessions =
                new SessionManager(new InMemoryAuthenticationStrategy().addUser("op", "pw"));
        AdminCli cli = new AdminCli(
                new AdminControlApi(sessions, Set.of("op"), new InMemoryAuditLog()).withRepository(service),
                sessions);
        cli.execute("login op pw");

        String out = cli.execute(verb + " P " + head.value());
        assertFalse(out.contains("unknown command"),
                "the drift report tells operators to run `" + verb + "`, and the CLI does not have it: " + out);
        assertTrue(out.contains("Dune"),
                "`" + verb + "` did not return the model the report sent the operator to inspect: " + out);
    }
}
