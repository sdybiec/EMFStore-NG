package com.humanfactor.emf.repository.it.editsession;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.editsession.ViewSnapshot;
import com.humanfactor.emf.repository.editsession.ViewCommand.AddReference;
import com.humanfactor.emf.repository.editsession.ViewCommand.BeginGroup;
import com.humanfactor.emf.repository.editsession.ViewCommand.Create;
import com.humanfactor.emf.repository.editsession.ViewCommand.Delete;
import com.humanfactor.emf.repository.editsession.ViewCommand.EndGroup;
import com.humanfactor.emf.repository.editsession.ViewCommand.MoveReference;
import com.humanfactor.emf.repository.editsession.ViewCommand.RemoveReference;
import com.humanfactor.emf.repository.editsession.ViewCommand.SetAttribute;
import com.humanfactor.emf.repository.editsession.ViewCommand.SetReference;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.client.ClientEditSessionSdkFactory;
import com.humanfactor.emf.repository.editsession.server.EditSessionHost;
import com.humanfactor.emf.repository.editsession.server.EditViewProtocol;
import com.humanfactor.emf.repository.editsession.ViewCommand;
import com.humanfactor.emf.repository.editsession.ViewSnapshot;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier B, build-out step 3 — the thin browser-view protocol ({@link EditViewProtocol}, design note
 * {@code docs/design/tier-b-buildout.md}). The view sends {@link ViewCommand} gestures (dispatch) and renders
 * the authoritative server-side model returned as a JSON projection (render); it holds no model of its own.
 * Verifies dispatch→render→commit, create/delete, grouped gestures, update-after-peer, command JSON round-trip,
 * and the unknown-view guard — all headless, driving the protocol directly.
 */
class EditViewProtocolTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("b0");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private SecuredRepositoryService server;
    private EditViewProtocol protocol;
    private SessionId alice;
    private SessionId bob;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        SessionManager sessions = new SessionManager(users);
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);
        protocol = new EditViewProtocol(new EditSessionHost(new ClientEditSessionSdkFactory(), server, 8));

        alice = sessions.login(new Credentials("alice", "pw")).id();
        bob = sessions.login(new Credentials("bob", "pw")).id();
        server.share(alice, "lib", library(), LOG);
        acl.grant("lib", "bob", Role.WRITER);
    }

    @Test
    void aDispatchedEditRendersAuthoritativeStateAndCommits() {
        ViewSnapshot opened = protocol.open("v", alice, "lib");
        assertEquals("orig", title(opened));
        assertFalse(opened.hasPending());

        ViewSnapshot edited = protocol.dispatch("v", new SetAttribute("b0", "title", "edited"));
        assertEquals("edited", title(edited)); // the render reflects the authoritative server-side model
        assertTrue(edited.hasPending());

        ViewSnapshot committed = protocol.commit("v", LOG);
        assertEquals("edited", title(committed));
        assertFalse(committed.hasPending());
        // And it is durable in the repository, not just in the view's render.
        assertEquals("edited", String.valueOf(
                server.checkout(alice, "lib").project().element(BOOK).getAttribute("title")));
    }

    @Test
    void createSetAndDeleteFlowThroughTheView() {
        protocol.open("v", alice, "lib");
        ModelElementId chapter = ModelElementId.fromString("c1");

        ViewSnapshot afterCreate = protocol.dispatch("v", new Create("c1", "Chapter"));
        assertTrue(decode(afterCreate).contains(chapter));

        protocol.dispatch("v", new SetAttribute("c1", "number", "1"));
        ViewSnapshot afterDelete = protocol.dispatch("v", new Delete("c1"));
        assertFalse(decode(afterDelete).contains(chapter)); // the render no longer shows it

        protocol.commit("v", LOG);
        Project committed = server.checkout(alice, "lib").project();
        assertFalse(committed.contains(chapter));
        assertTrue(committed.contains(BOOK));
    }

    @Test
    void aGroupedGestureLandsEveryEdit() {
        protocol.open("v", alice, "lib");
        ViewSnapshot grouped = protocol.dispatch("v", List.of(
                new BeginGroup(),
                new SetAttribute("b0", "title", "grouped"),
                new SetAttribute("b0", "author", "me"),
                new EndGroup()));
        assertTrue(grouped.hasPending());

        protocol.commit("v", LOG);
        ModelElement book = server.checkout(alice, "lib").project().element(BOOK);
        assertEquals("grouped", book.getAttribute("title"));
        assertEquals("me", book.getAttribute("author"));
    }

    @Test
    void updateRerendersAuthoritativeStateAfteraPeerCommit() {
        protocol.open("va", alice, "lib");
        protocol.open("vb", bob, "lib"); // opened at the old base
        protocol.dispatch("va", new SetAttribute("b0", "title", "from-A"));
        protocol.commit("va", LOG);

        ViewSnapshot updated = protocol.update("vb");
        assertEquals("FAST_FORWARDED", updated.outcome());
        assertEquals("from-A", title(updated)); // vb's view now shows the peer's committed state
    }

    @Test
    void viewCommandsRoundTripThroughJson() {
        List<ViewCommand> commands = List.of(
                new Create("e1", "Chapter"),
                new SetAttribute("e1", "title", "hello"),
                new SetReference("e1", "author", "a1"),
                new AddReference("e1", "sections", 0, List.of("s1", "s2")),
                new RemoveReference("e1", "sections", "s1"),
                new MoveReference("e1", "sections", "s2", 1),
                new Delete("e1"),
                new BeginGroup(),
                new EndGroup());
        for (ViewCommand command : commands) {
            assertEquals(command, ViewCommand.fromJson(command.toJson()), "round-trip: " + command);
        }
    }

    @Test
    void dispatchToanUnknownViewIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> protocol.dispatch("ghost", new SetAttribute("b0", "title", "x")));
    }

    // ---- helpers ---------------------------------------------------------------

    private static String title(ViewSnapshot snapshot) {
        return String.valueOf(decode(snapshot).element(BOOK).getAttribute("title"));
    }

    private static Project decode(ViewSnapshot snapshot) {
        return WireCodec.decodeProject(snapshot.model());
    }

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        project.addElement(book);
        return project;
    }
}
