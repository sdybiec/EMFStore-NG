package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.gateway.GatewayRequest;
import com.humanfactor.emf.repository.gateway.GatewayResponse;
import com.humanfactor.emf.repository.gateway.RepositoryGateway;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's REST/JSON gateway frontend (spec §3.2, Tiers B/C): a read-only web console reads the
 * shared Gutenberg library's history over the framework-agnostic {@link RepositoryGateway}. A concrete HTTP
 * server would adapt real requests to {@link GatewayRequest} and serialize {@link GatewayResponse} bodies to
 * JSON; here the gateway is driven directly, so the routes are exercised exactly as a browser client would
 * hit them: {@code POST /login}, then {@code GET /projects/{id}/head|history|branches} carrying the session.
 *
 * <p>The gateway sits over the same {@link SecuredRepositoryService} as every other frontend, so it inherits
 * authentication and authorization: a bad password is 401, a caller with no access is 403, and browser-side
 * <em>editing</em> is a v1 non-goal — the console reads, the SDK/CLI write.
 */
class RestGatewayFrontendSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book = ModelElementId.fromString("b0");

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private RepositoryService rs;
    private RepositoryGateway gateway;

    @BeforeEach
    void shareAndPublishHistory() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("reader", "pw").addUser("guest", "pw");
        sessions = new SessionManager(auth);
        acl = new AclAuthorizationStrategy();
        rs = new RepositoryService(new InMemoryPersistenceProvider());
        gateway = new RepositoryGateway(new SecuredRepositoryService(rs, sessions, acl), sessions);

        // Seed a few commits by different authors so the console has a history to show.
        InMemoryProject initial = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        initial.addElement(b0);
        rs.share(PROJECT, initial, log("alice", "share the Gutenberg library"));
        rs.commit(PROJECT, "trunk", retitle("carol", "annotate b0", "Grimms' Fairy Tales (annotated)"),
                log("carol", "annotate b0"));
        rs.commit(PROJECT, "trunk", retitle("dave", "second edition", "Grimms' Fairy Tales (2nd ed.)"),
                log("dave", "second edition"));

        acl.grantOwner(PROJECT, "alice");                                  // alice may read
        acl.grant(PROJECT, "reader", com.humanfactor.emf.repository.security.Role.READER);
        // guest is deliberately granted nothing
    }

    @Test
    void loginIssuesASessionAndRejectsBadCredentials() {
        assertEquals(401, gateway.handle(
                GatewayRequest.post("/login", null, Map.of("username", "alice", "password", "wrong"))).status());

        GatewayResponse ok = gateway.handle(
                GatewayRequest.post("/login", null, Map.of("username", "alice", "password", "pw")));
        assertEquals(200, ok.status());
        assertEquals("alice", ok.body().get("username"));
        assertNotNull(ok.body().get("sessionId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theConsoleReadsHeadHistoryAndBranches() {
        String session = sessionId("alice");

        // Head: the current version of trunk.
        GatewayResponse head = get("/projects/gutenberg/head", session);
        assertEquals(200, head.status());
        assertEquals("trunk", head.body().get("branch"));
        assertNotNull(head.body().get("version"));

        // History: one row per commit, with author / message / op-count — the console's changelog.
        GatewayResponse history = get("/projects/gutenberg/history", session);
        assertEquals(200, history.status());
        List<Map<String, Object>> versions = (List<Map<String, Object>>) history.body().get("versions");
        assertEquals(3, versions.size());
        List<Object> authors = versions.stream().map(v -> v.get("author")).toList();
        assertEquals(List.of("alice", "carol", "dave"), authors);
        assertEquals("annotate b0", versions.get(1).get("message"));

        // Branches: trunk today; a new branch shows up once created.
        assertEquals(List.of("trunk"), branchesVia(session));
        rs.createBranch(PROJECT, rs.headOf(PROJECT, "trunk"), "second-edition");
        assertTrue(branchesVia(session).containsAll(List.of("trunk", "second-edition")));
    }

    @Test
    void unauthenticatedAndUnauthorizedRequestsAreRefused() {
        assertEquals(401, get("/projects/gutenberg/history", null).status());        // no session
        assertEquals(403, get("/projects/gutenberg/history", sessionId("guest")).status()); // no ACL entry
        assertEquals(200, get("/projects/gutenberg/history", sessionId("reader")).status()); // READER may read

        // An unknown project is 403, not 404 — authorization is checked first, so existence isn't leaked.
        assertEquals(403, get("/projects/no-such-project/head", sessionId("alice")).status());
        // An unknown resource on a project the caller can see is a plain 404.
        assertEquals(404, get("/projects/gutenberg/does-not-exist", sessionId("alice")).status());
    }

    // ---- helpers ---------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private List<String> branchesVia(String session) {
        GatewayResponse r = get("/projects/gutenberg/branches", session);
        assertEquals(200, r.status());
        return (List<String>) r.body().get("branches");
    }

    private GatewayResponse get(String path, String session) {
        return gateway.handle(GatewayRequest.get(path, session, Map.of()));
    }

    private String sessionId(String user) {
        return sessions.login(new Credentials(user, "pw")).id().value();
    }

    private ChangePackage retitle(String author, String message, String title) {
        return new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, title)), log(author, message));
    }

    private LogMessage log(String author, String message) {
        return new LogMessage(author, Instant.ofEpochSecond(1_700), message);
    }
}
