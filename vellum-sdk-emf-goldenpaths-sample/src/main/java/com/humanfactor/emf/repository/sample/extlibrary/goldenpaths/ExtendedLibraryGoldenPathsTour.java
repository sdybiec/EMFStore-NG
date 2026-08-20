package com.humanfactor.emf.repository.sample.extlibrary.goldenpaths;

import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.cli.LocalServer;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.ServerConnection;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspace;
import com.humanfactor.emf.repository.clientkit.emf.workspace.EmfWorkspaceProject;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;

/**
 * The <b>Golden Paths</b> Extended Library tour: the same offline collaboration loop as
 * {@code vellum-sdk-emf-sample}, but driven through the built convenience layer
 * ({@link EmfWorkspace} / {@link EmfWorkspaceProject}, {@link LocalServer}) and edited with the <b>type-safe
 * generated</b> Extended Library classes — {@code book.setTitle("…")}, {@code book.setAuthor(writer)},
 * {@code book.setCategory(BookCategory.SCIENCE_FICTION_LITERAL)} — instead of reflective {@code eSet}. See
 * {@code docs/design/emf-goldenpaths-sample.md}.
 *
 * <p>Two librarians, <b>Ada</b> and <b>Bob</b>, curate one shared library over an embedded {@link LocalServer}.
 * The deterministic scenes (1–5) run in-process and are asserted inline, so the tour doubles as a regression test
 * ({@code ExtendedLibraryGoldenPathsTourTest}). Scenes 6–10 are scaffolded with a pointer to the layer each lives
 * at today (see the design note's operation→verb table): live events and outcomes are handle verbs; do/undo,
 * attachments, history, and presence still drop to the kit / Jetty, and are candidate handle extensions.
 */
public final class ExtendedLibraryGoldenPathsTour {

    private static final String PROJECT = "library";
    private final EmfModelMapper mapper = new EmfModelMapper();

    public static void main(String[] args) {
        try {
            new ExtendedLibraryGoldenPathsTour().run();
            say("\nAll asserted Golden-Paths scenes passed.");
        } catch (RuntimeException failure) {
            say("TOUR FAILED: " + failure.getMessage());
            throw failure;
        }
    }

    /** Runs the asserted core loop; returns normally iff every invariant held. */
    public void run() {
        try (LocalServer server = LocalServer.inMemory().withUser("ada", "pw").start()) {
            ServerConnection conn = InProcessServerConnection.of(server.service());
            provisionShareAndConverge(conn);
            resolveAConflict(conn);
            scaffoldedScenes();
        }
    }

    // ---- Scenes 1–4: provision & share, two checkouts, offline divergence, commit-with-rebase convergence --------

    private void provisionShareAndConverge(ServerConnection conn) {
        // 1 — Provision & share a seeded Extended Library, type-safe, through the EMF Golden Path handle.
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(PROJECT, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed the library");
        say("1. Provision & share — Ada shared '" + PROJECT + "' (a Library with one Writer and one Book)");

        // 2 — Bob checks out the head into his own write-through EMF workspace.
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(PROJECT, EXTLibraryPackage.eINSTANCE);
        require("Foundation".equals(book(bob, "b0").getTitle()), "Bob checked out the seeded book");
        say("2. Checkout — Bob opened a write-through EmfProject at head");

        // 3 — Offline divergence, edited as ordinary type-safe EMF (recorded automatically by the handle).
        ada.edit(res -> book(res, "b0").setTitle("Foundation and Empire"));          // scalar retitle
        bob.edit(res -> {                                                            // create + containment + eOpposite
            Library lib = (Library) res.getContents().get(0);
            Book second = EXTLibraryFactory.eINSTANCE.createBook();
            second.setTitle("Second Foundation");
            second.setCategory(BookCategory.SCIENCE_FICTION_LITERAL);
            lib.getStock().add(second);
            second.setAuthor((Writer) res.getEObject("w0"));                          // Book.author ↔ Writer.books
        });
        require(ada.dirty() && bob.dirty(), "both workspaces have pending edits");
        say("3. Offline divergence — Ada retitles b0; Bob adds a Book authored by w0 (disjoint)");

        // 4 — Commit with rebase and converge. Ada pushes first; Bob's push rebases under PreferLocal, then both
        //     replicas reach the one server head.
        ada.push("retitle Foundation");
        bob.push("add Second Foundation", new PreferLocalPolicy());
        ada.update(); // recorder auto-suspended around the apply — Bob's new book lands without echoing
        require(ada.baseVersion().equals(bob.baseVersion()), "both replicas converged to one head");
        require(libraryOf(ada).getBooks().size() == 2 && libraryOf(bob).getBooks().size() == 2,
                "both replicas carry both books");
        require("Foundation and Empire".equals(book(ada, "b0").getTitle()),
                "Ada's retitle survived the merge");
        say("4. Commit-with-rebase convergence — both replicas at one head, two books, Ada's retitle intact");

        ada.close();
        bob.close();
    }

    // ---- Scene 5: conflict detection & resolution -----------------------------------------------------------------

    private void resolveAConflict(ServerConnection conn) {
        String proj = "conflict-library";
        EmfWorkspaceProject ada = EmfWorkspace.of(conn, "ada", java.time.Clock.systemUTC())
                .share(proj, buildSeed(), EXTLibraryPackage.eINSTANCE, "seed");
        EmfWorkspaceProject bob = EmfWorkspace.of(conn, "bob", java.time.Clock.systemUTC())
                .checkout(proj, EXTLibraryPackage.eINSTANCE);

        // Both edit the SAME feature offline — a real collision.
        ada.edit(res -> book(res, "b0").setTitle("Ada's Foundation"));
        bob.edit(res -> book(res, "b0").setTitle("Bob's Foundation"));
        ada.push("ada retitles");

        // Detect: a plain update under the safe default reports CONFLICT and changes nothing.
        UpdateResult attempt = bob.update();
        require(attempt.status() == UpdateResult.Status.CONFLICT, "the collision is detected, not silently merged");

        // Resolve: pick a policy (keep Bob's edit, rebased onto head), then push cleanly.
        bob.resolve(new PreferLocalPolicy());
        bob.push("bob retitles (resolved)");
        require("Bob's Foundation".equals(book(bob, "b0").getTitle()), "PreferLocal kept Bob's title through resolve");
        say("5. Conflict resolution — collision detected, resolved keep-local, re-committed");

        ada.close();
        bob.close();
    }

    // ---- Scenes 6–10: scaffolded (each names the layer it lives at; see the design note's operation→verb table) --

    private void scaffoldedScenes() {
        todo("6. Live auto-update", "RemoteChangeWatch.onRemoteChange / awaitRemoteChange over LocalServer HTTP (a handle verb)");
        todo("7. Do / undo", "CommandStackChangeRecorder + EditingDomain — a gap: not yet an EmfWorkspaceProject verb");
        todo("8. Attachments", "BlobService / HttpBlobTransport (kit) — not yet folded onto the handle");
        todo("9. History & revert", "HttpHistoryGateway (kit) — not yet folded onto the handle");
        todo("10. Presence", "JettyHttpServer.withPresence — LocalServer is JDK-only (no WebSocket)");
    }

    // ---- type-safe fixture + helpers ------------------------------------------------------------------------------

    /** A one-Library seed with a Writer (w0) and a Book (b0) authored by that writer — authored type-safely. */
    private Project buildSeed() {
        ResourceSet rs = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource res = (XMIResource) rs.createResource(URI.createURI("extlibrary-seed.xmi"));
        EXTLibraryFactory f = EXTLibraryFactory.eINSTANCE;

        Library library = f.createLibrary();
        library.setName("Metropolitan Central Library");
        Writer writer = f.createWriter();
        writer.setName("Isaac Asimov");
        Book book = f.createBook();
        book.setTitle("Foundation");
        book.setPages(255);
        book.setAuthor(writer);                       // eOpposite: writer.getBooks() now contains book

        library.getWriters().add(writer);
        library.getStock().add(book);
        res.getContents().add(library);
        res.setID(library, "lib");
        res.setID(writer, "w0");
        res.setID(book, "b0");
        return mapper.toProject(res);
    }

    private static Book book(EmfWorkspaceProject p, String id) {
        return (Book) p.eObject(id);
    }

    private static Book book(XMIResource res, String id) {
        return (Book) res.getEObject(id);
    }

    private static Library libraryOf(EmfWorkspaceProject p) {
        return (Library) p.resource().getContents().get(0);
    }

    private static void require(boolean condition, String what) {
        if (!condition) {
            throw new IllegalStateException("tour invariant failed: " + what);
        }
    }

    private static void todo(String title, String how) {
        say(title + " — [scaffold] " + how);
    }

    private static void say(String line) {
        System.out.println(line);
    }
}
