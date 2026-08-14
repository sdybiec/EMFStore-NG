package com.humanfactor.emf.repository.presence;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The production presence authorizer (design note presence-websocket-channel.md): READ-gated over the real
 * {@link SecuredRepositoryService}. Headless — the security decision needs no WebSocket.
 */
class RepositoryPresenceAuthorizerTest {

    private static final String P = "proj";

    private SessionManager sessions;
    private SecuredRepositoryService secured;
    private RepositoryPresenceAuthorizer authorizer;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(auth);
        secured = new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()),
                sessions, new AclAuthorizationStrategy());
        authorizer = new RepositoryPresenceAuthorizer(secured, sessions);
    }

    private SessionId loginAs(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    private void shareProjectAs(SessionId owner) {
        InMemoryProject project = new InMemoryProject();
        project.addElement(ModelElement.create(ModelElementId.fromString("book"), "Book"));
        secured.share(owner, P, project, new LogMessage("alice", java.time.Instant.EPOCH, "init"));
    }

    @Test
    void aReaderIsAuthorizedAsThemselves() {
        SessionId alice = loginAs("alice");
        shareProjectAs(alice); // alice becomes ADMIN (which includes READ)

        PresenceAuthorizer.Decision decision = authorizer.authorize(alice.value(), P);
        assertEquals(PresenceAuthorizer.Outcome.AUTHORIZED, decision.outcome());
        assertEquals("alice", decision.username(), "the username is the authenticated session's, not a client value");
    }

    @Test
    void aGrantedReaderIsAuthorized() {
        SessionId alice = loginAs("alice");
        shareProjectAs(alice);
        secured.grantRole(alice, P, "bob", Role.READER);

        SessionId bob = loginAs("bob");
        PresenceAuthorizer.Decision decision = authorizer.authorize(bob.value(), P);
        assertEquals(PresenceAuthorizer.Outcome.AUTHORIZED, decision.outcome());
        assertEquals("bob", decision.username());
    }

    @Test
    void aValidSessionWithoutReadIsDenied() {
        SessionId alice = loginAs("alice");
        shareProjectAs(alice);

        SessionId bob = loginAs("bob"); // no grant on P
        assertEquals(PresenceAuthorizer.Outcome.DENIED, authorizer.authorize(bob.value(), P).outcome());
    }

    @Test
    void aRevokedReaderIsDeniedAfterRevocation() {
        SessionId alice = loginAs("alice");
        shareProjectAs(alice);
        secured.grantRole(alice, P, "bob", Role.READER);
        SessionId bob = loginAs("bob");
        assertEquals(PresenceAuthorizer.Outcome.AUTHORIZED, authorizer.authorize(bob.value(), P).outcome());

        secured.revokeRole(alice, P, "bob");
        assertEquals(PresenceAuthorizer.Outcome.DENIED, authorizer.authorize(bob.value(), P).outcome(),
                "once READ is revoked, a re-handshake is denied — the revocation sticks");
    }

    @Test
    void aMissingSessionIsUnauthenticated() {
        assertEquals(PresenceAuthorizer.Outcome.UNAUTHENTICATED, authorizer.authorize(null, P).outcome());
        assertEquals(PresenceAuthorizer.Outcome.UNAUTHENTICATED, authorizer.authorize("", P).outcome());
    }

    @Test
    void anUnknownSessionIsUnauthenticated() {
        assertEquals(PresenceAuthorizer.Outcome.UNAUTHENTICATED,
                authorizer.authorize(SessionId.create().value(), P).outcome());
    }
}
