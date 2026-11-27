package com.humanfactor.emf.repository.it.example;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.clientkit.emf.workspace.KeptCopies;
import com.humanfactor.emf.repository.clientkit.samples.LargeModelSample;
import com.humanfactor.emf.repository.clientkit.samples.LargeModelSample.Closed;
import com.humanfactor.emf.repository.clientkit.samples.LargeModelSample.Opened;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;

/**
 * {@link LargeModelSample} is the pattern its class note says it is, against a real server over HTTP: the first
 * launch on a machine checks out, every later one resumes, and a launch that never closed cleanly costs the next
 * one a checkout and nothing else.
 *
 * <p>A sample is read as the way to do it, so a sample that quietly checked out every time would teach the slow
 * path with the fast path's name on it. These tests hold what a reader would copy: how each launch opened, and
 * that what it opened is the project.
 */
class TheLargeModelSampleResumesTest {

    private static final String PROJECT = LargeModelSample.DEFAULT_PROJECT_ID;
    private static final int ELEMENTS = 1_000;

    @TempDir
    Path dir;

    private RepositoryHttpServer server;
    private RepositoryHttpClient client;
    private EmfWorkspace workspace;
    private KeptCopies kept;
    private final EPackage metamodel = LargeModelSample.metamodel();

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("ada", "pw");
        SessionManager sessions = new SessionManager(users);
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        server = new RepositoryHttpServer(
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy()), sessions, 0).start();
        client = new RepositoryHttpClient(URI.create("http://localhost:" + server.port()), HttpClient.newHttpClient());
        client.login("ada", "pw");
        client.share(PROJECT, LargeModelSample.syntheticLibrary(ELEMENTS), new LogMessage("ada", Instant.EPOCH, "s"));
        workspace = EmfWorkspace.of(ServerConnection.http(client), "sample-test", Clock.systemUTC());
        kept = KeptCopies.in(dir.resolve("kept"));
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void theFirstLaunchChecksOutAndSaysWhy() {
        Opened first = LargeModelSample.open(workspace, kept, PROJECT, metamodel);

        assertFalse(first.resumed());
        assertEquals("nothing was kept for it", first.checkedOutBecause().orElse(""));
        assertEquals(ELEMENTS, objectsIn(first.project()), "the whole project");
        first.project().close();
    }

    @Test
    void aCleanCloseKeepsACopyAndTheNextLaunchResumesFromIt() {
        Opened first = LargeModelSample.open(workspace, kept, PROJECT, metamodel);
        Closed closed = LargeModelSample.close(kept, first.project());
        assertEquals(java.util.Optional.empty(), closed.notKeptBecause(), "kept");

        Opened second = LargeModelSample.open(workspace, kept, PROJECT, metamodel);

        assertTrue(second.resumed(), () -> "checked out because " + second.checkedOutBecause());
        assertEquals(ELEMENTS, objectsIn(second.project()), "the whole project, from the copy");
        assertFalse(second.project().dirty(), "reading the copy back is not an edit");
        second.project().close();
    }

    @Test
    void whatWasCommittedElsewhereSinceIsInTheProjectItResumes() {
        LargeModelSample.close(kept, LargeModelSample.open(workspace, kept, PROJECT, metamodel).project());
        EmfWorkspaceProject elsewhere = EmfWorkspace.of(ServerConnection.http(client), "elsewhere", Clock.systemUTC())
                .checkout(PROJECT, metamodel);
        elsewhere.edit(res -> {
            EObject book = res.getEObject("book-1");
            book.eSet(book.eClass().getEStructuralFeature("title"), "Retitled elsewhere");
        });
        elsewhere.push("retitled");
        elsewhere.close();

        Opened resumed = LargeModelSample.open(workspace, kept, PROJECT, metamodel);

        assertTrue(resumed.resumed(), () -> "checked out because " + resumed.checkedOutBecause());
        EObject book = resumed.project().eObject("book-1");
        assertEquals("Retitled elsewhere", book.eGet(book.eClass().getEStructuralFeature("title")));
        resumed.project().close();
    }

    @Test
    void aLaunchThatNeverClosedCleanlyCostsTheNextOneACheckoutAndNothingElse() {
        LargeModelSample.close(kept, LargeModelSample.open(workspace, kept, PROJECT, metamodel).project());
        Opened crashed = LargeModelSample.open(workspace, kept, PROJECT, metamodel);
        assertTrue(crashed.resumed());
        crashed.project().close(); // as a crash would leave it: closed without a keep

        Opened next = LargeModelSample.open(workspace, kept, PROJECT, metamodel);

        assertFalse(next.resumed(), "the copy was offered to the launch that crashed, and to no other");
        assertEquals(ELEMENTS, objectsIn(next.project()));
        next.project().close();
    }

    @Test
    void aCopyResumeRefusesIsReportedAsTheCheckoutItBecameWithTheReason() throws Exception {
        LargeModelSample.close(kept, LargeModelSample.open(workspace, kept, PROJECT, metamodel).project());
        // A record from before lineages were kept: the copy is there, and resume will not trust it.
        Path record = dir.resolve("kept").resolve(PROJECT + ".version");
        String version = java.nio.file.Files.readAllLines(record, StandardCharsets.UTF_8).get(0);
        java.nio.file.Files.writeString(record, version + "\n", StandardCharsets.UTF_8);

        Opened opened = LargeModelSample.open(workspace, kept, PROJECT, metamodel);

        assertFalse(opened.resumed(), "a refused copy is a checkout, and the sample must not call it a resume");
        assertTrue(opened.checkedOutBecause().orElse("").contains("history"), opened.toString());
        assertEquals(ELEMENTS, objectsIn(opened.project()));
        opened.project().close();
    }

    @Test
    void aCloseWithWorkNeverPushedKeepsNothingAndSaysSo() {
        Opened opened = LargeModelSample.open(workspace, kept, PROJECT, metamodel);
        opened.project().edit(res -> {
            EObject book = res.getEObject("book-2");
            book.eSet(book.eClass().getEStructuralFeature("title"), "never pushed");
        });

        Closed closed = LargeModelSample.close(kept, opened.project());

        assertTrue(closed.notKeptBecause().orElse("").contains("never committed"), closed.toString());
        assertFalse(LargeModelSample.open(workspace, kept, PROJECT, metamodel).resumed());
    }

    @Test
    void mainLaunchesTwiceAndPrintsACheckoutThenAResume() {
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        PrintStream was = System.out;
        System.setOut(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try {
            LargeModelSample.main(new String[] {"http://localhost:" + server.port(), "ada", "pw", "500",
                    dir.resolve("main-kept").toString(), "from-main"});
        } finally {
            System.setOut(was);
        }

        String out = printed.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("shared from-main, 500 elements"), out);
        assertTrue(out.contains("launch 1: checked out in full"), out);
        assertTrue(out.contains("launch 2: resumed from the kept copy"), out);
        assertEquals(2, out.split("close: kept a copy", -1).length - 1, out);
    }

    private static int objectsIn(EmfWorkspaceProject project) {
        int n = 0;
        for (var all = project.resource().getAllContents(); all.hasNext(); all.next()) {
            n++;
        }
        return n;
    }
}
