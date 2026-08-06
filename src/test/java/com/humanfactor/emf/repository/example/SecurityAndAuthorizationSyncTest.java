package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.ecore.resource.ResourceSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tutorial's security story (spec §10): the shared Gutenberg library is served through a
 * {@link SecuredRepositoryService}, so every call carries a {@link SessionId} that is authenticated and
 * authorized before it reaches the repository. <b>Authentication</b> turns credentials into a session (a
 * bad password never gets one); <b>authorization</b> is a per-project ACL of roles — {@code ADMIN ⊇ WRITER
 * ⊇ READER} — checked against each action's minimum (checkout needs READ, commit needs WRITE, sharing makes
 * the sharer the project's ADMIN owner). A user with the wrong role, or none, is refused before any state
 * is read or changed.
 *
 * <p>Runs on a small {@code library220} instance so the guards are shown on the real model, in-process. The
 * same {@code SecuredRepositoryService} sits behind the HTTP transport, where a logged-in client carries its
 * session token on every request.
 */
class SecurityAndAuthorizationSyncTest {

    private static final String PROJECT = "library";
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private EmfModelMapper mapper;
    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private SecuredRepositoryService service;
    private SessionId aliceSession;
    private VersionId shared;

    @BeforeEach
    void secureAndShare() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        GutenbergLibrary.metamodel(mapper, rs); // library220 schema (small instance built below)

        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "alice-pw").addUser("bob", "bob-pw").addUser("carol", "carol-pw");
        sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();
        service = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);

        // Alice authenticates and shares the library — sharing makes her its ADMIN owner.
        aliceSession = login("alice", "alice-pw");
        shared = service.share(aliceSession, PROJECT, smallLibrary(), log).id();
    }

    @Test
    void authenticationRejectsBadCredentials() {
        assertThrows(AuthenticationException.class, () -> sessions.login(new Credentials("alice", "wrong")));
    }

    @Test
    void theOwnerCanReadAndWrite() {
        // Alice (ADMIN) reads and writes freely.
        assertEquals("Grimms' Fairy Tales", title(service.checkout(aliceSession, PROJECT)));
        service.commit(aliceSession, PROJECT, Branch.DEFAULT, shared, retitle("Grimms' Fairy Tales (owner rev)"), log);
        assertEquals("Grimms' Fairy Tales (owner rev)", title(service.checkout(aliceSession, PROJECT)));
    }

    @Test
    void aReaderCanCheckOutButNotCommit() {
        SessionId bob = login("bob", "bob-pw");

        // With no role on the project, even reading is refused.
        assertThrows(AccessDeniedException.class, () -> service.checkout(bob, PROJECT));

        acl.grant(PROJECT, "bob", Role.READER);
        assertEquals("Grimms' Fairy Tales", title(service.checkout(bob, PROJECT))); // reading now allowed

        // A READER may not commit — WRITE requires at least WRITER.
        assertThrows(AccessDeniedException.class, () ->
                service.commit(bob, PROJECT, Branch.DEFAULT, shared, retitle("bob was here"), log));
    }

    @Test
    void grantingWriteLetsAUserCommit() {
        SessionId bob = login("bob", "bob-pw");
        acl.grant(PROJECT, "bob", Role.WRITER);

        service.commit(bob, PROJECT, Branch.DEFAULT, shared, retitle("bob's authorized edit"), log);
        assertEquals("bob's authorized edit", title(service.checkout(bob, PROJECT)));
    }

    @Test
    void aUserWithoutAnyRoleIsDeniedEntirely() {
        SessionId carol = login("carol", "carol-pw"); // authenticates fine, but has no ACL entry
        assertThrows(AccessDeniedException.class, () -> service.checkout(carol, PROJECT));
        assertThrows(AccessDeniedException.class, () -> service.headOf(carol, PROJECT, Branch.DEFAULT));
    }

    // ---- helpers ---------------------------------------------------------------

    private SessionId login(String user, String password) {
        return sessions.login(new Credentials(user, password)).id();
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }

    private String title(CheckoutResult checkout) {
        return (String) checkout.project().element(book).getAttribute("title");
    }

    /** A small library220 project: Jacob Grimm and one of his tales. */
    private Project smallLibrary() {
        InMemoryProject project = new InMemoryProject();
        ModelElement lib = ModelElement.create(ModelElementId.fromString("library"), "Library");
        lib.setAttribute("name", "Demonstration Library");
        ModelElement grimm = ModelElement.create(ModelElementId.fromString("w0"), "Writer");
        grimm.setAttribute("firstName", "Jacob");
        grimm.setAttribute("lastName", "Grimm");
        ModelElement tale = ModelElement.create(book, "Book");
        tale.setAttribute("title", "Grimms' Fairy Tales");
        tale.references("author").add(ModelElementId.fromString("w0"));
        lib.references("writers").add(ModelElementId.fromString("w0"));
        lib.references("borrowedBooks").add(book);
        project.addElement(lib);
        project.addElement(grimm);
        project.addElement(tale);
        return project;
    }
}
