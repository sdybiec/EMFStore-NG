package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecuredRepositoryServiceTest {

    private static final String P = "proj";
    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(auth);
        acl = new AclAuthorizationStrategy();
        secured = new SecuredRepositoryService(new RepositoryService(new InMemoryPersistenceProvider()),
                sessions, acl);
    }

    private SessionId loginAs(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private ChangePackage setTitle(Object oldV, Object newV) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", oldV, newV)), log);
    }

    @Test
    void sharerBecomesAdminAndCanReadAndWrite() {
        SessionId alice = loginAs("alice");
        var v0 = secured.share(alice, P, initial(), log);
        assertEquals(Role.ADMIN, acl.roleOf(P, "alice"));

        assertDoesNotThrow(() -> secured.checkout(alice, P));
        assertDoesNotThrow(() -> secured.commit(alice, P, "trunk", v0.id(), setTitle(null, "A"), log));
    }

    @Test
    void idempotentCommitTokenIsDeDuplicated() {
        SessionId alice = loginAs("alice");
        var v0 = secured.share(alice, P, initial(), log);

        com.humanfactor.emf.repository.protocol.CommitToken token =
                com.humanfactor.emf.repository.protocol.CommitToken.create();
        var first = secured.commit(alice, P, "trunk", v0.id(), setTitle(null, "A"), log, token);
        // A retry with the same token (base now stale) returns the already-committed version.
        var retry = secured.commit(alice, P, "trunk", v0.id(), setTitle(null, "A"), log, token);

        assertEquals(first.id(), retry.id());
        assertEquals(2, secured.getHistory(alice, P, "trunk").size()); // v0 + one commit only
    }

    @Test
    void unauthorizedUserIsDeniedReadAndWrite() {
        SessionId alice = loginAs("alice");
        secured.share(alice, P, initial(), log);

        SessionId bob = loginAs("bob"); // no grant on P
        assertThrows(AccessDeniedException.class, () -> secured.checkout(bob, P));
        assertThrows(AccessDeniedException.class,
                () -> secured.commit(bob, P, "trunk", null, setTitle(null, "B"), log));
    }

    @Test
    void revokingARoleNotifiesTheRevocationListener() {
        SessionId alice = loginAs("alice");
        secured.share(alice, P, initial(), log);
        secured.grantRole(alice, P, "bob", Role.READER);

        String[] captured = {null};
        secured.withRevocationListener((projectId, user) -> captured[0] = projectId + "/" + user);
        secured.revokeRole(alice, P, "bob"); // the production wiring passes presenceHub::disconnect here

        assertEquals(P + "/bob", captured[0]);
    }

    @Test
    void adminCanGrantWriterWhoThenCommits() {
        SessionId alice = loginAs("alice");
        var v0 = secured.share(alice, P, initial(), log);

        secured.grantAccess(alice, P, "bob", Role.WRITER);
        SessionId bob = loginAs("bob");
        assertDoesNotThrow(() -> secured.checkout(bob, P));
        assertTrue(secured.commit(bob, P, "trunk", v0.id(), setTitle(null, "B-writes"), log) != null);
    }

    @Test
    void writerCannotAdminister() {
        SessionId alice = loginAs("alice");
        secured.share(alice, P, initial(), log);
        secured.grantAccess(alice, P, "bob", Role.WRITER);

        SessionId bob = loginAs("bob");
        assertThrows(AccessDeniedException.class,
                () -> secured.grantAccess(bob, P, "bob", Role.ADMIN));
    }

    @Test
    void invalidSessionIsRejected() {
        assertThrows(AuthenticationException.class,
                () -> secured.checkout(SessionId.create(), P));
    }
}
