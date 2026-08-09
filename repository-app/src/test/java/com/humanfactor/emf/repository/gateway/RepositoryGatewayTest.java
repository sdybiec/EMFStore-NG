package com.humanfactor.emf.repository.gateway;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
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

class RepositoryGatewayTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "m");

    private SessionManager sessions;
    private RepositoryGateway gateway;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(auth);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        SecuredRepositoryService secured = new SecuredRepositoryService(rs, sessions, acl);
        gateway = new RepositoryGateway(secured, sessions);

        // seed a project via the (unsecured) engine path and grant alice access
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(book, "Book"));
        rs.share(P, initial, log);
        rs.commit(P, "trunk", new ChangePackage(
                List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);
        acl.grantOwner(P, "alice");
    }

    private String login() {
        return sessions.login(new Credentials("alice", "pw")).id().value();
    }

    @Test
    void loginReturnsSessionId() {
        GatewayResponse r = gateway.handle(
                GatewayRequest.post("/login", null, Map.of("username", "alice", "password", "pw")));
        assertEquals(200, r.status());
        assertEquals("alice", r.body().get("username"));
    }

    @Test
    void missingSessionIsUnauthorized() {
        GatewayResponse r = gateway.handle(GatewayRequest.get("/projects/proj/history", null, Map.of()));
        assertEquals(401, r.status());
    }

    @Test
    @SuppressWarnings("unchecked")
    void historyRouteReturnsVersionRows() {
        GatewayResponse r = gateway.handle(
                GatewayRequest.get("/projects/proj/history", login(), Map.of()));
        assertEquals(200, r.status());
        List<Map<String, Object>> versions = (List<Map<String, Object>>) r.body().get("versions");
        assertEquals(2, versions.size()); // v0 + one commit
        assertEquals("EMF".length() > 0 ? "alice" : "", versions.get(1).get("author"));
        assertEquals(1, versions.get(1).get("operations"));
    }

    @Test
    void headAndBranchesRoutes() {
        String sid = login();
        GatewayResponse head = gateway.handle(GatewayRequest.get("/projects/proj/head", sid, Map.of()));
        assertEquals("v1", head.body().get("version"));

        GatewayResponse branches = gateway.handle(GatewayRequest.get("/projects/proj/branches", sid, Map.of()));
        assertEquals(List.of("trunk"), branches.body().get("branches"));
    }

    @Test
    void unknownRouteIs404() {
        assertEquals(404, gateway.handle(GatewayRequest.get("/nope", login(), Map.of())).status());
    }
}
