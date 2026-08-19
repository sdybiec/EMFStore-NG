package com.humanfactor.emf.repository.sample.extlibrary;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.InteractiveMergePolicy;
import com.humanfactor.emf.repository.merge.MergeChoice;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.function.Supplier;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;

/**
 * A narrated, headless walkthrough of the Vellum offline collaboration loop over the classic <b>Extended Library</b>
 * metamodel — the runnable companion to {@code docs/design/emf-extlibrary-sample-app.md}.
 *
 * <p>Two librarians, <b>Ada</b> and <b>Bob</b>, curate one shared library. Each edits its own checked-out copy with
 * ordinary EMF — {@code EcoreUtil.create}, {@code eSet}, containment {@code EList} edits on a live {@code XMIResource} —
 * and a {@link NotificationChangeRecorder} translates those EMF notifications into Vellum's neutral operation algebra.
 * The edits then {@code share} / {@code checkout} / {@code commit} / {@code update} through the client SDK spine
 * ({@link ProjectSpace} + {@link SynchronizationController}) against an embedded in-process {@link RepositoryService},
 * so the whole sample runs with just a JDK.
 *
 * <p><b>What this scaffold demonstrates today</b> (a deterministic, asserted spine): provision + share of a seeded
 * Extended Library; two checkouts into write-through {@link EmfProject}s; concurrent offline edits that collide on one
 * {@code Book.title} (forcing a rebase/merge) plus disjoint edits (a page count, a new {@code Book} with its
 * {@code author}); optimistic commit-with-rebase; and convergence of both replicas to the one server head. This
 * exercises containment ({@code Library.stock}), a bidirectional reference with {@code eOpposite}
 * ({@code Book.author} ↔ {@code Writer.books}), scalar attributes, element creation, and operation-based merge.
 *
 * <p><b>What is scaffolded for later</b> (see the same-named methods, each pointing at the design note and the
 * {@code repository-integration-tests} {@code it/example/*} test that already demonstrates it): conflict resolution
 * under explicit merge policies / an interactive {@code MergeSession}; live SSE auto-update ({@code AutoUpdater}); EMF
 * command-stack do/undo ({@code CommandStackChangeRecorder}); blob attachments ({@code BlobService}); history + tags
 * ({@code HistoryGateway}) and historical checkout; and presence ({@code PresenceManager}). The richer EMF features the
 * metamodel carries but this spine does not yet edit — the {@code BookCategory} enum, the {@code Library.people}
 * feature map, {@code unsettable}/derived features — are pinned for fidelity by {@code ExtendedLibraryRoundTripTest}.
 */
public final class ExtendedLibraryTour {

    private static final String ECORE = "/models/extlibrary.ecore";
    private static final String PROJECT_ID = "extended-library";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage extlib;
    private final EClass libraryClass;
    private final EClass bookClass;
    private final EClass writerClass;
    private long clock = 1_000; // deterministic commit timestamps; never Instant.now()

    public ExtendedLibraryTour() {
        this.extlib = mapper.loadMetamodel(mapper.newResourceSet(), ecoreUri()).get(0);
        this.libraryClass = (EClass) extlib.getEClassifier("Library");
        this.bookClass = (EClass) extlib.getEClassifier("Book");
        this.writerClass = (EClass) extlib.getEClassifier("Writer");
    }

    public static void main(String[] args) {
        TourResult result = new ExtendedLibraryTour().run();
        if (!result.converged()) {
            throw new IllegalStateException("the tour did not converge — see the transcript above");
        }
    }

    /** The result of a tour run — enough for a test to assert on. */
    public record TourResult(boolean converged, String headVersion, int headElementCount) {}

    /** Runs the full narrated tour and returns its outcome. */
    public TourResult run() {
        say("=== Vellum × Extended Library — a Workspace SDK tour ===");
        RepositoryService server = new RepositoryService(new InMemoryPersistenceProvider());

        // Scene 1 — provision a seeded library and share it.
        Version base = provisionAndShare(server);
        say("1. Ada shared the seeded library at version " + base.id());

        // Scene 2 — two librarians check the project out into write-through EMF models.
        Librarian ada = checkout("Ada", server);
        Librarian bob = checkout("Bob", server);
        say("2. Ada and Bob each checked out the library");

        // Scene 3 — go offline and edit. Ada and Bob collide on b0's title; each also makes disjoint edits.
        ada.retitle("b0", "The Litigators (Ada's cut)");
        ada.setPages("b1", 512);
        ada.addBook("b3", "New Arrival", 128, "w0");
        bob.retitle("b0", "The Litigators (Bob's cut)"); // collides with Ada on b0.title → forces a merge
        bob.setPages("b2", 640);
        say("3. Ada and Bob edited offline (colliding on b0.title, plus disjoint edits)");

        // Scene 4 — optimistic commit with rebase, then drain everyone to the one head.
        ada.syncWithRebase();
        bob.syncWithRebase(); // rejected against Ada's moved head → rebases (PreferLocal) → re-commits
        ada.drain();
        bob.drain();
        say("4. Both committed with rebase and drained to head");

        Project head = server.checkout(PROJECT_ID).project();
        boolean converged = head.equals(ada.state()) && head.equals(bob.state());
        say("   convergence: both replicas equal the server head → " + converged);

        // Scenes 5–10. Scenes 5 (conflict) and 7 (do/undo) are fully wired; the rest are scaffolded with pointers.
        conflictResolutionScene(server);
        liveAutoUpdateScene();
        doUndoScene(server);
        attachmentsScene();
        historyScene();
        presenceScene();

        say("=== tour complete ===");
        return new TourResult(converged, server.checkout(PROJECT_ID).project() == null ? "?" : head.toString(),
                count(head));
    }

    // ---- Scene 1: provision + share -------------------------------------------------------------------------------

    private Version provisionAndShare(RepositoryService server) {
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource seed = (XMIResource) rs.createResource(URI.createURI("extended-library.xmi"));

        EObject library = create(seed, "lib", libraryClass);
        library.eSet(feature(libraryClass, "name"), "Metropolitan Central Library");
        seed.getContents().add(library);

        // Writers are top-level for this spine (the Library.people FeatureMap containment is exercised for fidelity in
        // ExtendedLibraryRoundTripTest); Books live under the containment reference Library.stock, each with an author.
        EObject ada = writer(seed, "w0", "Ada", "Turing");
        EObject grace = writer(seed, "w1", "Grace", "Hopper");
        seed.getContents().add(ada);
        seed.getContents().add(grace);

        addBookTo(library, seed, "b0", "The Litigators", 380, ada);
        addBookTo(library, seed, "b1", "Digital Minimalism", 304, grace);
        addBookTo(library, seed, "b2", "Dune", 412, grace);

        return server.share(PROJECT_ID, mapper.toProject(seed), log("seed", "share the seeded library"));
    }

    private EObject writer(XMIResource resource, String id, String first, String last) {
        EObject w = create(resource, id, writerClass);
        w.eSet(feature(writerClass, "firstName"), first);
        w.eSet(feature(writerClass, "lastName"), last);
        return w;
    }

    /** Creates a Book under the library's containment {@code stock} and sets its required single {@code author}. */
    private void addBookTo(EObject library, XMIResource resource, String id, String title, int pages, EObject author) {
        EObject book = create(resource, id, bookClass);
        book.eSet(feature(bookClass, "title"), title);
        book.eSet(feature(bookClass, "pages"), pages);
        elements(library, "stock").add(book);           // containment
        book.eSet(feature(bookClass, "author"), author); // bidirectional single ref (maintains Writer.books opposite)
    }

    // ---- Scene 2: one librarian's checked-out, write-through EMF workspace -----------------------------------------

    private Librarian checkout(String name, RepositoryService server) {
        return new Librarian(name, server);
    }

    /**
     * One librarian: a checked-out {@link EmfProject} (a live {@code XMIResource} kept in lock-step with the pending
     * operation log), a {@link NotificationChangeRecorder} that turns EMF edits into operations, and a
     * {@link SynchronizationController} that commits/updates against the server. Edits are ordinary EMF.
     */
    private final class Librarian {
        private final String name;
        private final XMIResource resource;
        private final NotificationChangeRecorder recorder;
        private final SynchronizationController controller;

        Librarian(String name, RepositoryService server) {
            this.name = name;
            CheckoutResult co = server.checkout(PROJECT_ID);
            ResourceSet rs = mapper.newResourceSet(extlib);
            this.resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-" + name + ".xmi"));
            EmfProject project = new EmfProject(resource, extlib);
            ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
            this.recorder = new NotificationChangeRecorder(resource);
            recorder.install(space);
            this.controller = new SynchronizationController(server, space);
        }

        void retitle(String bookId, String title) {
            book(bookId).eSet(feature(bookClass, "title"), title);
        }

        void setPages(String bookId, int pages) {
            book(bookId).eSet(feature(bookClass, "pages"), pages);
        }

        /** Creates a new Book (under {@code stock}) authored by an existing writer — a create + containment + ref. */
        void addBook(String bookId, String title, int pages, String authorId) {
            EObject library = resource.getEObject("lib");
            addBookTo(library, resource, bookId, title, pages, resource.getEObject(authorId));
        }

        /** Optimistic commit; on REJECTED, rebase onto head (PreferLocal) with the recorder suspended, then retry. */
        void syncWithRebase() {
            for (int attempt = 0; attempt < 16; attempt++) {
                CommitResult r = controller.commit(log(name, "round commit"));
                if (r.status() == CommitResult.Status.COMMITTED || r.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                    return;
                }
                suspendedUpdate(() -> controller.update(new PreferLocalPolicy()));
            }
            throw new IllegalStateException(name + " did not converge its commit");
        }

        /** Pull forward to the current head (pending already empty), recorder suspended so applied ops don't echo. */
        void drain() {
            for (int attempt = 0; attempt < 16; attempt++) {
                if (suspendedUpdate(controller::update).status() == UpdateResult.Status.UP_TO_DATE) {
                    return;
                }
            }
            throw new IllegalStateException(name + " did not reach head");
        }

        Project state() {
            return mapper.toProject(resource);
        }

        private EObject book(String id) {
            return resource.getEObject(id);
        }

        /**
         * The load-bearing seam (design note §"Option 5"): while {@code update()} applies an incoming span to the live
         * write-through {@link EmfProject}, the notification recorder must be suspended, or those applied mutations are
         * echoed back as new local edits.
         */
        private UpdateResult suspendedUpdate(Supplier<UpdateResult> update) {
            recorder.suspend();
            try {
                return update.get();
            } finally {
                recorder.resume();
            }
        }
    }

    // ---- Scenes 5–10: scaffolded, with pointers to the design note and the existing example each mirrors -----------

    /**
     * Conflict detection and resolution (spec §8, §9). Two clients edit the same {@code Book.title} offline;
     * {@link FineGrainedConflictDetection} (per element <em>and feature</em>) tells a genuine collision apart from
     * coexisting edits. The scene shows a plain {@code update()} <em>reporting</em> the collision and leaving the
     * workspace untouched, then resolving the same collision three ways: keep-local ({@link PreferLocalPolicy}),
     * take-incoming ({@link PreferIncomingPolicy}), and — across two independent collisions in one update — an
     * {@link InteractiveMergePolicy} that answers each decision on its own. The conflict machinery is at the operation
     * level and driver-agnostic, so this drives it through the neutral {@link ApiChangeRecorder} over the same
     * write-through {@link EmfProject} models the rest of the tour edits with EMF — a focused, suspend-free view.
     * Mirrors {@code it/example/ConflictResolutionSyncTest}.
     */
    private void conflictResolutionScene(RepositoryService server) {
        ModelElementId b0 = ModelElementId.fromString("b0");
        ModelElementId b1 = ModelElementId.fromString("b1");
        ModelElementId b2 = ModelElementId.fromString("b2");

        // (a) Detect, then keep-local. Ada and Bob both retitle b2; Ada commits, Bob's plain update reports CONFLICT,
        //     then Bob resolves keeping his edit and commits.
        ConflictClient ada = conflictClient("Ada", server);
        ConflictClient bob = conflictClient("Bob", server);
        ada.recorder().setAttribute(b2, "title", "Dune (Ada's cut)");
        require(ada.controller().commit(log("Ada", "retitle b2")).status() == CommitResult.Status.COMMITTED,
                "Ada committed her retitle");
        bob.recorder().setAttribute(b2, "title", "Dune (Bob's cut)");
        require(bob.controller().update().status() == UpdateResult.Status.CONFLICT,
                "Bob's plain update detects the same-feature collision");
        require("Dune (Bob's cut)".equals(bob.project().element(b2).getAttribute("title")),
                "a plain update leaves Bob's workspace exactly as it was");
        require(bob.controller().update(new PreferLocalPolicy()).status() == UpdateResult.Status.MERGED,
                "keep-local merges the collision");
        require("Dune (Bob's cut)".equals(bob.project().element(b2).getAttribute("title")),
                "Bob's edit is kept through the merge");
        require(bob.controller().commit(log("Bob", "keep my title")).status() == CommitResult.Status.COMMITTED,
                "Bob committed the kept edit");

        // (b) Take-incoming. A fresh pair collides on b1; the loser takes the incoming value and has nothing to commit.
        ConflictClient cara = conflictClient("Cara", server);
        ConflictClient dan = conflictClient("Dan", server);
        cara.recorder().setAttribute(b1, "title", "Minimalism (Cara's cut)");
        cara.controller().commit(log("Cara", "retitle b1"));
        dan.recorder().setAttribute(b1, "title", "Minimalism (Dan's cut)");
        require(dan.controller().update(new PreferIncomingPolicy()).status() == UpdateResult.Status.MERGED,
                "take-incoming merges the collision");
        require("Minimalism (Cara's cut)".equals(dan.project().element(b1).getAttribute("title")),
                "the incoming edit won; Dan's was dropped");
        require(dan.controller().commit(log("Dan", "nothing to commit")).status() == CommitResult.Status.NOTHING_TO_COMMIT,
                "the loser has nothing left to commit");

        // (c) Interactive. Two independent collisions in one update, resolved differently: keep mine on b0, take theirs
        //     on b2 — the per-conflict choice a merge UI gives a user, which no single blanket policy expresses.
        ConflictClient eve = conflictClient("Eve", server);
        ConflictClient finn = conflictClient("Finn", server);
        eve.recorder().setAttribute(b0, "title", "E-b0");
        eve.recorder().setAttribute(b2, "title", "E-b2");
        eve.controller().commit(log("Eve", "retitle b0 and b2"));
        finn.recorder().setAttribute(b0, "title", "F-b0");
        finn.recorder().setAttribute(b2, "title", "F-b2");
        InteractiveMergePolicy interactive = new InteractiveMergePolicy(decision -> {
            ModelElementId element = decision.localOperations().get(0).modelElementId();
            return element.equals(b0) ? MergeChoice.ACCEPT_LOCAL : MergeChoice.ACCEPT_INCOMING;
        });
        require(finn.controller().update(interactive).status() == UpdateResult.Status.MERGED,
                "the interactive merge resolves both collisions");
        require(interactive.presented().size() == 2, "two independent decisions were raised, one per colliding book");
        require("F-b0".equals(finn.project().element(b0).getAttribute("title")), "b0: Finn kept his local title");
        require("E-b2".equals(finn.project().element(b2).getAttribute("title")), "b2: Finn took the incoming title");
        finn.controller().commit(log("Finn", "split outcome"));

        say("5. Conflict resolution — detected a same-feature collision, then resolved it keep-local, take-incoming, "
                + "and per-conflict (interactive: kept b0, took b2)");
    }

    /** A conflict-scene client: a write-through {@link EmfProject} edited through the neutral recorder, with
     *  fine-grained (per element+feature) detection so coexisting edits and true collisions are told apart. */
    private record ConflictClient(EmfProject project, ProjectSpace space,
                                  SynchronizationController controller, ApiChangeRecorder recorder) {}

    private ConflictClient conflictClient(String clientId, RepositoryService server) {
        CheckoutResult co = server.checkout(PROJECT_ID);
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-" + clientId + ".xmi"));
        EmfProject project = new EmfProject(resource, extlib);
        ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
        SynchronizationController controller =
                new SynchronizationController(server, space, Branch.DEFAULT, new FineGrainedConflictDetection(), clientId);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new ConflictClient(project, space, controller, recorder);
    }

    private void liveAutoUpdateScene() {
        todo("6. Live auto-update",
                "Over an embedded RepositoryHttpServer, attach an AutoUpdater with an SseCommitNotifier to Bob; when "
                        + "Ada commits a BookCategory change, Bob's replica updates itself and fires an AutoUpdateEvent. "
                        + "See it/example/AutoUpdateOverSseTest and RealtimeSyncOverJettyTest.");
    }

    /**
     * Do / undo through an EMF.Edit {@link EditingDomain} + undoable {@link BasicCommandStack}, recorded by a
     * {@link CommandStackChangeRecorder}. A {@link SetCommand} retitles a Book; {@code undo()} reverts it and
     * {@code redo()} restores it — and the recorder flushes on <em>execute, undo, and redo</em>, so each is captured as
     * a further Vellum operation (pending grows 1 → 2 → 3) and the local model stays in lock-step with the operation
     * log. The redone edit then commits and a peer sees it at head — do/undo woven into the collaboration loop.
     * Mirrors {@code it/example/EditingDomainCommandTest}, but end to end against the server.
     */
    private void doUndoScene(RepositoryService server) {
        CheckoutResult co = server.checkout(PROJECT_ID);
        ResourceSet rs = mapper.newResourceSet(extlib);
        XMIResource resource = mapper.toResource(co.project(), extlib, rs, URI.createURI("library-doundo.xmi"));

        BasicCommandStack stack = new BasicCommandStack();
        EditingDomain domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack, rs);
        EmfProject project = new EmfProject(resource, extlib);
        ProjectSpace space = new ProjectSpace(PROJECT_ID, project, co.version());
        CommandStackChangeRecorder recorder = new CommandStackChangeRecorder(resource, stack);
        recorder.install(space);
        SynchronizationController controller = new SynchronizationController(server, space);

        EObject book = resource.getEObject("b1");
        EStructuralFeature title = feature(bookClass, "title");
        Object original = book.eGet(title);
        String edited = original + " (annotated)";

        // Do — a command mutates the model and records one operation.
        stack.execute(SetCommand.create(domain, book, title, edited));
        require(edited.equals(book.eGet(title)), "do: the title is set");
        require(space.pendingOperations().size() == 1, "do: one operation recorded");

        // Undo — the model reverts and the reverse is itself recorded.
        stack.undo();
        require(java.util.Objects.equals(original, book.eGet(title)), "undo: the title reverted");
        require(space.pendingOperations().size() == 2, "undo: its reverse recorded");

        // Redo — the edit returns, recorded again.
        stack.redo();
        require(edited.equals(book.eGet(title)), "redo: the title restored");
        require(space.pendingOperations().size() == 3, "redo: recorded again");

        // Commit the (net) edit; a peer checkout sees the redone title at head.
        CommitResult r = controller.commit(log("Ada", "retitle b1 via command stack (do/undo/redo)"));
        require(r.status() == CommitResult.Status.COMMITTED, "the command-stack edit committed");
        Object headTitle = server.checkout(PROJECT_ID).project()
                .element(ModelElementId.fromString("b1")).getAttribute("title");
        require(edited.equals(headTitle), "a peer sees the redone title at head");

        say("7. Do / undo — SetCommand on b1.title, undo, redo (pending 1→2→3), committed; a peer reads \"" + edited + "\"");
    }

    private void attachmentsScene() {
        todo("8. Attachments (blobs)",
                "Attach a cover-image blob to a Book via WorkspaceSdk.dir(...) + BlobService.attach, commit, and let "
                        + "the other librarian open it. See it/example/WorkbenchAttachmentsOverHttpTest.");
    }

    private void historyScene() {
        todo("9. History & revert",
                "List versions via HistoryGateway.history, tag the shared version, then WorkspaceSdk.checkoutVersion "
                        + "to revisit an earlier state. See the history live tests under repository-rcp/com.vellum.workbench.tests.");
    }

    private void presenceScene() {
        todo("10. Presence",
                "Both librarians announceHere on the same Library element; each sees the other via PresenceManager. "
                        + "See the presence tests under repository-integration-tests/it/presence.");
    }

    // ---- small helpers --------------------------------------------------------------------------------------------

    private EObject create(XMIResource resource, String id, EClass type) {
        EObject o = EcoreUtil.create(type);
        resource.setID(o, id); // fix the id before the create notification so the recorder reports a stable identity
        return o;
    }

    private EStructuralFeature feature(EClass type, String name) {
        EStructuralFeature f = type.getEStructuralFeature(name);
        if (f == null) {
            throw new IllegalStateException("no feature " + name + " on " + type.getName());
        }
        return f;
    }

    @SuppressWarnings("unchecked")
    private EList<EObject> elements(EObject owner, String feature) {
        return (EList<EObject>) owner.eGet(feature(owner.eClass(), feature));
    }

    private LogMessage log(String author, String comment) {
        return new LogMessage(author, Instant.ofEpochSecond(clock++), comment);
    }

    private static int count(Project project) {
        int n = 0;
        for (var ignored : project.elementIds()) {
            n++;
        }
        return n;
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

    private static URI ecoreUri() {
        try {
            var url = ExtendedLibraryTour.class.getResource(ECORE);
            if (url == null) {
                throw new IllegalStateException(ECORE + " is not on the classpath");
            }
            try {
                Path onDisk = Path.of(url.toURI());
                if (Files.isRegularFile(onDisk)) {
                    return URI.createFileURI(onDisk.toAbsolutePath().toString());
                }
            } catch (RuntimeException | java.net.URISyntaxException notAFile) {
                // packaged inside a jar → fall through and copy to a temp file
            }
            Path tmp = Files.createTempFile("extlibrary", ".ecore");
            tmp.toFile().deleteOnExit();
            try (var in = ExtendedLibraryTour.class.getResourceAsStream(ECORE)) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            return URI.createFileURI(tmp.toAbsolutePath().toString());
        } catch (Exception e) {
            throw new IllegalStateException("could not locate " + ECORE, e);
        }
    }
}
