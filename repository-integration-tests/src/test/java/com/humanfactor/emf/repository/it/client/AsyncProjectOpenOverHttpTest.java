package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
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
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the Model Explorer's async-open behaviour end to end, over a real HTTP server: expanding a large
 * project that has not been opened yet must show a "Loading…" placeholder <b>immediately</b> — without reading
 * the snapshot on the UI thread — and swap in the real children once a background thread has materialized it.
 *
 * <p>The on-disk snapshot is genuine: a structured project is shared and checked out <em>over the wire</em> into
 * a durable {@link WorkspaceView}, then the workbench is "restarted" (a fresh {@code WorkspaceView} restored
 * from the same directory) so the {@link ProjectSpaceView} is unopened exactly as it is when the tree first paints.
 *
 * <p>The RCP tier ({@code WorkspaceContentProvider} / {@code WorkspaceLabelProvider}) is SWT/JFace and cannot run
 * headless, so this test drives the same decision it makes — {@code node.isOpen() ? real children : placeholder +
 * schedule background open} — and maps the result through the same labels ({@code LoadingNode → "Loading…"},
 * {@code StructuredEntry → node.name()}). It exercises the production {@link ProjectSpaceView#isOpen()} /
 * {@link ProjectSpaceView#open()} seam the provider relies on.
 */
class AsyncProjectOpenOverHttpTest {

    private static final String PROJECT = "gutenberg";
    private static final String MODEL_NAME = "Gutenberg Library";
    private static final String LIBRARY_NS = "http://www.humanfactor.com/Library/2.2.0";
    private static final int DOMAIN_ELEMENTS = 800; // enough that opening the snapshot is real, non-trivial work
    private static final LogMessage LOG = new LogMessage("alice", Instant.ofEpochSecond(1_700), "share");
    private static final String LOADING = "Loading…";

    private RepositoryHttpServer server;
    private URI baseUri;

    @BeforeEach
    void start() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        baseUri = URI.create("http://localhost:" + server.port());
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void placeholderShowsImmediatelyThenRealChildrenSwapInAfterBackgroundOpen(@TempDir Path root) throws Exception {
        // 1) Share a structured project over HTTP and check it out into a durable workspace on disk.
        RepositoryHttpClient alice = new RepositoryHttpClient(baseUri, HttpClient.newHttpClient());
        alice.login("alice", "pw");
        alice.share(PROJECT, structuredGutenberg(), LOG);

        WorkspaceView workspace = WorkspaceView.atRoot(root);
        workspace.restore();
        CheckoutResult checkout = alice.checkout(PROJECT, Branch.DEFAULT);
        workspace.checkout(PROJECT, PROJECT, checkout, new ServerRef("srv")); // writes state.snap
        workspace.persist();

        // 2) "Restart" the workbench: a fresh workspace restored from the same directory. The node is present but
        //    UNOPENED — restore reads the registry, never the per-project snapshot — exactly as the tree first paints.
        WorkspaceView restarted = WorkspaceView.atRoot(root);
        restarted.restore();
        ProjectSpaceView node = restarted.project(PROJECT).orElseThrow();
        assertFalse(node.isOpen(), "a freshly restored project is not opened until the tree expands it");

        // 3) Drive the content provider's decision. A gate holds the background open so the placeholder frame is
        //    observable deterministically; a latch signals when the open has actually completed.
        ExecutorService opener = Executors.newSingleThreadExecutor();
        CountDownLatch releaseOpen = new CountDownLatch(1);
        CountDownLatch opened = new CountDownLatch(1);
        AtomicReference<List<String>> lastRender = new AtomicReference<>();
        List<String> renderLog = new CopyOnWriteArrayList<>();

        // getChildren(project): open ? real children : placeholder + schedule the open once (mirrors the provider).
        //
        // ONCE, and enforced rather than described. The provider schedules one background open per unopened node;
        // re-rendering while it is pending must not queue another. Without the guard the thousand-render loop below
        // queues a thousand opens, and the extra 999 outlive the test: `close()` nulls ProjectSpaceView's memo, so
        // each one re-enters the store after @TempDir has removed state.snap, dies with an uncaught
        // IllegalStateException and takes its pool worker with it (ThreadPoolExecutor then replaces the worker,
        // which is why the thread names climb into the hundreds). None of that failed the test -- the assertions
        // only ever needed the FIRST open to succeed -- so it surfaced as a wall of stack traces in a green
        // Windows log, and reproduces here with a 1 ms sleep in the task body.
        AtomicBoolean scheduled = new AtomicBoolean();
        Runnable scheduleOpen = () -> {
            if (!scheduled.compareAndSet(false, true)) {
                return; // already pending: the provider does not re-schedule while an open is in flight
            }
            opener.execute(() -> {
            await(releaseOpen);            // stand in for "the snapshot read takes a while"
            node.open();                   // the genuine materialization: deserialize state.snap + replay pending log
            // asyncExec analog: back on the "UI thread" the provider calls viewer.refresh(project) -> re-render.
            List<String> real = render(node, null);
            lastRender.set(real);
            renderLog.add("refresh:" + real);
            opened.countDown();
            });
        };

        // Frame 1 — the user expands the twisty. The provider must return the placeholder without blocking.
        long t0 = System.nanoTime();
        List<String> firstFrame = render(node, scheduleOpen);
        long placeholderMicros = (System.nanoTime() - t0) / 1_000;
        renderLog.add("expand:" + firstFrame);
        assertEquals(List.of(LOADING), firstFrame, "the tree shows a Loading… placeholder immediately");
        assertFalse(node.isOpen(), "the snapshot was NOT read on the calling (UI) thread");

        // The calling thread stays responsive: many re-renders while the open is still pending all return fast and
        // keep showing the placeholder — nothing here blocks on the background open.
        for (int i = 0; i < 1_000; i++) {
            assertEquals(List.of(LOADING), render(node, scheduleOpen));
        }
        assertFalse(node.isOpen(), "still not open while the background thread is gated");

        // 4) Let the background open run to completion — the placeholder swaps out for the real children.
        releaseOpen.countDown();
        assertTrue(opened.await(30, TimeUnit.SECONDS), "the background open completed");
        opener.shutdown();
        // Nothing this test started may outlive it. The fixture it runs against -- the @TempDir holding
        // state.snap -- is torn down the moment this method returns, so a task still draining afterwards is
        // running against a directory that is being deleted underneath it. Waiting here is what makes the
        // teardown ordered instead of raced, and it fails loudly if a future change queues work again.
        assertTrue(opener.awaitTermination(30, TimeUnit.SECONDS),
                "a background open was still running after the test finished with it");

        assertTrue(node.isOpen(), "the project is now materialized");
        List<String> secondFrame = lastRender.get();
        assertEquals(List.of(MODEL_NAME), secondFrame, "the real model node replaced the placeholder");

        // The materialized graph is the genuine large snapshot that came over the wire, not a stub.
        assertTrue(node.open().project().contains(id("domain-0")), "the checked-out domain graph is present");
        assertEquals(DOMAIN_ELEMENTS + 2, count(node.open().project().elementIds()),
                "structure root + model node + every domain element materialized");

        // The observed sequence the user sees in the tree: Loading… first, real content second.
        assertEquals("expand:[" + LOADING + "]", renderLog.get(0));
        assertEquals("refresh:[" + MODEL_NAME + "]", renderLog.get(renderLog.size() - 1));
        assertTrue(placeholderMicros < 500_000, "the placeholder frame returned promptly (" + placeholderMicros + "µs)");
        node.close();
    }

    /**
     * The content provider's getChildren(project) mapped through the label provider: an open project renders its
     * real child names; an unopened one renders the placeholder and schedules the background open (once).
     */
    private static List<String> render(ProjectSpaceView node, Runnable scheduleOpen) {
        if (node.isOpen()) {
            return node.list("").stream().map(DirNode::name).toList(); // StructuredEntry -> node.name()
        }
        if (scheduleOpen != null) {
            scheduleOpen.run();
        }
        return List.of(LOADING); // LoadingNode -> "Loading…"
    }

    /** A structured project: reserved root + a "Gutenberg Library" Model node, over a bulky domain graph. */
    private static InMemoryProject structuredGutenberg() {
        InMemoryProject p = new InMemoryProject();

        ModelElement root = ModelElement.create(structureRoot(), "ProjectStructure");
        root.setAttribute("name", "/");
        p.addElement(root);

        ModelElementId domainRoot = id("domain-0");
        ModelElement model = ModelElement.create(id("model-gutenberg"), "Model");
        model.setAttribute("name", MODEL_NAME);
        model.setAttribute("metamodelNsUri", LIBRARY_NS);
        model.references("container").add(structureRoot());
        model.references("root").add(domainRoot);
        p.addElement(model);

        for (int i = 0; i < DOMAIN_ELEMENTS; i++) {
            ModelElement book = ModelElement.create(id("domain-" + i), "Book");
            book.setAttribute("title", "Book " + i);
            if (i > 0) {
                book.references("container").add(domainRoot); // a plain domain node, not part of the reserved structure
            }
            p.addElement(book);
        }
        return p;
    }

    private static ModelElementId structureRoot() {
        // Mirrors Structure.STRUCTURE_ROOT so DirectoryFacade.resolve("") finds the reserved root.
        return ModelElementId.fromString("structure:root");
    }

    private static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static int count(Iterable<?> it) {
        int n = 0;
        for (Object ignored : it) {
            n++;
        }
        return n;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting on latch");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
