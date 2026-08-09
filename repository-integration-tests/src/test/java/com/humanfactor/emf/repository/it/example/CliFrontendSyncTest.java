package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.cli.Cli;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's command-line frontend (spec §3.2, Tier A): the whole collaboration workflow driven through
 * the headless {@link Cli}, one text command at a time, over the same {@link SecuredRepositoryService} the
 * SDK uses. A session reads like a real terminal transcript — {@code login}, {@code share}, build a library
 * with {@code create}/{@code set}, {@code commit}, {@code branch}, {@code history} — and two users
 * collaborate, a stale commit is rejected and then resolved with {@code update --prefer-local}.
 *
 * <p>{@code Cli.execute} runs one line and returns its output, so the frontend is exercised exactly as a
 * user would type it; this test asserts on the transcript.
 */
class CliFrontendSyncTest {

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private SecuredRepositoryService server;

    @BeforeEach
    void bootServer() {
        InMemoryAuthenticationStrategy auth = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("bob", "pw");
        sessions = new SessionManager(auth);
        acl = new AclAuthorizationStrategy();
        server = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);
    }

    private Cli cli() {
        return new Cli(server, sessions);
    }

    @Test
    void aFullGutenbergCollaborationThroughTheCli() {
        // Alice logs in, shares the library, and builds a small model command by command.
        Cli alice = cli();
        assertTrue(alice.execute("login alice pw").contains("logged in as alice"));
        assertTrue(alice.execute("share gutenberg").startsWith("shared gutenberg"));
        assertEquals("created library : Library", alice.execute("create library Library"));
        assertEquals("set library.name = Project Gutenberg", alice.execute("set library name Project Gutenberg"));
        assertEquals("created w0 : Writer", alice.execute("create w0 Writer"));
        alice.execute("set w0 firstName Jacob");
        assertEquals("created b0 : Book", alice.execute("create b0 Book"));
        assertEquals("set b0.title = Grimms' Fairy Tales", alice.execute("set b0 title Grimms' Fairy Tales"));
        assertTrue(alice.execute("commit seed the library").startsWith("committed"));

        // The session's identity and history are visible through the CLI.
        assertEquals("alice", alice.execute("whoami"));
        String log = alice.execute("history");
        assertTrue(log.contains("alice: share gutenberg"), log);
        assertTrue(log.contains("alice: seed the library"), log);

        // Alice opens a branch off the current head.
        assertTrue(alice.execute("branch drafts").startsWith("created branch drafts"));

        // Bob is granted write access and checks the library out to collaborate.
        acl.grant("gutenberg", "bob", Role.WRITER);
        Cli bob = cli();
        bob.execute("login bob pw");
        assertTrue(bob.execute("checkout gutenberg").startsWith("checked out gutenberg"));
        assertEquals("already up to date", bob.execute("update"));

        // Both retitle book b0 concurrently — a collision.
        bob.execute("set b0 title Grimms' Fairy Tales (Bob's cut)");
        alice.execute("set b0 title Grimms' Fairy Tales (annotated)");
        assertTrue(alice.execute("commit alice retitles b0").startsWith("committed"));

        // Bob's commit is rejected against Alice's newer head; he updates keeping his edit, then commits.
        assertTrue(bob.execute("commit bob retitles b0").startsWith("commit rejected"));
        assertTrue(bob.execute("update --prefer-local").startsWith("merged to"));
        assertTrue(bob.execute("commit bob retitles b0").startsWith("committed"));

        // The history now shows the whole collaboration, both authors present.
        String finalLog = bob.execute("history");
        assertTrue(finalLog.contains("alice: alice retitles b0"), finalLog);
        assertTrue(finalLog.contains("bob: bob retitles b0"), finalLog);
    }

    @Test
    void theCliGuardsAndGuidesTheUser() {
        Cli cli = cli();

        // Mutating commands require a login; the error is actionable.
        String denied = cli.execute("share gutenberg");
        assertTrue(denied.startsWith("error:"), denied);
        assertTrue(denied.contains("not logged in"), denied);

        // help lists the commands; an unknown command is reported, not thrown.
        assertTrue(cli.execute("help").contains("commands:"));
        assertTrue(cli.execute("frobnicate").startsWith("error: unknown command"));
    }
}
