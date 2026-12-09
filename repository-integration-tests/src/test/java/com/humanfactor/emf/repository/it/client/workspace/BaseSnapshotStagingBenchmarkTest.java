package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.workspace.FilesystemWorkspaceStore;
import com.humanfactor.emf.repository.client.workspace.ProjectSpaceHandle;
import com.humanfactor.emf.repository.client.workspace.ServerRef;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * <b>What staging the base snapshot costs a workbench sync on a large live model.</b>
 *
 * <p>Since 2026-12-08 a space opened through the filesystem store stages its base snapshot before every move of its
 * log: a copy of the project, taken on the model thread, then streamed to disk and forced. On the workbench path
 * nothing wrote that snapshot after a sync before, so this is new work on every commit and every update, and the copy
 * runs on the display thread, where its time is a frozen window. This measures both, at sizes up to Sonoteca's
 * 628,146 elements, against the same sync with staging switched off.
 *
 * <h2>How</h2>
 * A library of {@code vellum.bench.books} books (comma-separated sizes; default 10,000 and 100,000) is shared as the
 * workbench shares one, checked out as a {@link StructuredEmfProject} and made durable through
 * {@link FilesystemWorkspaceStore}, which installs the staging. Each round commits one retitle and takes one
 * fast-forward update of another user's retitle, once staged and once not, in ABBA order so a container that slows
 * down over the run charges both sides equally. Model work runs inline through a runner that times it, which is what
 * the display thread would be doing for that long. The copy and the forced write are also timed on their own.
 *
 * <h2>The guards</h2>
 * <ol>
 *   <li>Every commit committed and every update updated, so no side is fast because it did nothing.</li>
 *   <li>A staged sync rewrote {@code state.snap} and an unstaged one did not — read from the file's modification
 *       time and size — so "staged" and "unstaged" are what the labels say.</li>
 *   <li>A reopen through the store, from the last staged snapshot, holds as many elements as the live project, at the
 *       same version, so the write being timed is a whole one.</li>
 * </ol>
 * No time is asserted. Medians are reported with their range; a single run is one sample (CLAUDE.md, Timing).
 */
class BaseSnapshotStagingBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.ofEpochSecond(2_000), "edit");
    private static final String PROJECT = "staging-bench";
    private static final EPackage LIBRARY;
    private static final EClass LIBRARY_CLASS;
    private static final EClass BOOK;
    private static final EAttribute TITLE;
    private static final EReference BOOKS;

    static {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        LIBRARY = f.createEPackage();
        LIBRARY.setName("lib");
        LIBRARY.setNsURI("http://example.org/staging-bench/library");
        LIBRARY.setNsPrefix("lib");
        BOOK = f.createEClass();
        BOOK.setName("Book");
        TITLE = f.createEAttribute();
        TITLE.setName("title");
        TITLE.setEType(EcorePackage.Literals.ESTRING);
        BOOK.getEStructuralFeatures().add(TITLE);
        LIBRARY_CLASS = f.createEClass();
        LIBRARY_CLASS.setName("Library");
        BOOKS = f.createEReference();
        BOOKS.setName("books");
        BOOKS.setEType(BOOK);
        BOOKS.setContainment(true);
        BOOKS.setUpperBound(-1);
        LIBRARY_CLASS.getEStructuralFeatures().add(BOOKS);
        LIBRARY.getEClassifiers().add(BOOK);
        LIBRARY.getEClassifiers().add(LIBRARY_CLASS);
    }

    @TempDir Path root;

    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void stagingCostOnALiveModel() throws IOException {
        int rounds = Integer.getInteger("vellum.bench.rounds", 5);
        for (String size : System.getProperty("vellum.bench.books", "10000,100000").split(",")) {
            measure(Integer.parseInt(size.trim()), rounds);
        }
    }

    private void measure(int books, int rounds) throws IOException {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(books), LOG);

        long t = System.nanoTime();
        CheckoutResult checkout = service.checkout(PROJECT);
        StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(LIBRARY));
        long openMs = ms(t);
        XMIResource library = project.resourceFor(LIBRARY);
        int elements = count(project);

        Path dir = Files.createDirectories(root.resolve("b" + books));
        FilesystemWorkspaceStore store = new FilesystemWorkspaceStore(dir);
        String slot = store.projectSlot(PROJECT, "local");
        ProjectSpaceHandle handle = new ProjectSpaceHandle(PROJECT, "local", new ServerRef("s"), checkout.version(), slot);
        ProjectSpace space = new ProjectSpace(PROJECT, project, checkout.version());
        long[] model = {0};
        space.useModelThread(work -> {
            long start = System.nanoTime();
            work.run();
            model[0] += System.nanoTime() - start;
        });
        store.enableDurability(space, handle);
        store.writeSnapshot(slot, project.copy(), checkout.version());
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(library);
        recorder.install(() -> space);
        SynchronizationController controller = new SynchronizationController(service, space);
        Path snap = Path.of(slot).resolve("state.snap");

        // Components on their own: the copy the display thread pays for, and the forced write the worker pays for.
        List<Long> copyMs = new ArrayList<>();
        List<Long> writeMs = new ArrayList<>();
        long snapBytes = 0;
        for (int i = 0; i < 3; i++) {
            t = System.nanoTime();
            Project copy = project.copy();
            copyMs.add(ms(t));
            Path out = dir.resolve("component.snap");
            t = System.nanoTime();
            try (FileOutputStream file = new FileOutputStream(out.toFile())) {
                WireCodec.writeProjectStream(copy, file);
                file.getChannel().force(true);
            }
            writeMs.add(ms(t));
            snapBytes = Files.size(out);
        }

        List<Long>[] commitMs = lists(2);
        List<Long>[] commitModelMs = lists(2);
        List<Long>[] updateMs = lists(2);
        List<Long>[] updateModelMs = lists(2);
        int edit = 0;
        // RETRY-POLICY: none, and this is not a retry loop. It is one client on a server nothing else writes to,
        // making one commit and taking one update per step; each must succeed the first time, and the assertions
        // below fail the run if one does not. The rounds are repetitions of a measurement, not attempts.
        for (int round = 0; round < rounds; round++) {
            boolean[] order = round % 2 == 0 ? new boolean[] {true, false, false, true}
                    : new boolean[] {false, true, true, false};
            for (boolean staged : order) {
                int side = staged ? 0 : 1;
                if (staged) {
                    store.enableDurability(space, handle); // reinstalls the store's staging
                } else {
                    space.stageBaseSnapshotsThrough(null);
                }

                // A commit of one local retitle.
                retitle(library, "b" + (edit % books), "mine " + edit);
                FileTime before = Files.getLastModifiedTime(snap);
                model[0] = 0;
                t = System.nanoTime();
                CommitResult committed = controller.commit(LOG);
                commitMs[side].add(ms(t));
                commitModelMs[side].add(model[0] / 1_000_000);
                assertEquals(CommitResult.Status.COMMITTED, committed.status());
                assertSnapshotMoved(staged, snap, before, space.baseVersion());

                // A fast-forward update bringing in another user's retitle.
                String other = "b" + ((edit + books / 2) % books);
                service.commit(PROJECT, Branch.DEFAULT, new ChangePackage(List.of(new AttributeOperation(
                        ModelElementId.fromString(other), "title", null, "theirs " + edit)), LOG), LOG);
                before = Files.getLastModifiedTime(snap);
                model[0] = 0;
                recorder.suspend();
                t = System.nanoTime();
                UpdateResult updated;
                try {
                    updated = controller.update();
                } finally {
                    recorder.resume();
                }
                updateMs[side].add(ms(t));
                updateModelMs[side].add(model[0] / 1_000_000);
                assertEquals(UpdateResult.Status.UPDATED, updated.status());
                assertSnapshotMoved(staged, snap, before, space.baseVersion());
                edit++;
            }
        }

        // The last sync staged? Make it so, then prove the staged snapshot is the whole project.
        store.enableDurability(space, handle);
        retitle(library, "b0", "final");
        assertEquals(CommitResult.Status.COMMITTED, controller.commit(LOG).status());
        VersionId last = space.baseVersion();
        space.close();
        t = System.nanoTime();
        ProjectSpace reopened = store.open(handle);
        long reopenMs = ms(t);
        assertEquals(last, reopened.baseVersion());
        assertEquals(elements, count(reopened.project()), "the staged snapshot is not the whole project");
        reopened.close();

        System.out.printf(Locale.ROOT,
                "BENCH books=%d elements=%d snapshotBytes=%d open=%dms reopen=%dms%n"
                        + "BENCH   copy  median %s   write+force median %s%n"
                        + "BENCH   commit  staged %s  unstaged %s   model-thread staged %s  unstaged %s%n"
                        + "BENCH   update  staged %s  unstaged %s   model-thread staged %s  unstaged %s%n",
                books, elements, snapBytes, openMs, reopenMs, stat(copyMs), stat(writeMs),
                stat(commitMs[0]), stat(commitMs[1]), stat(commitModelMs[0]), stat(commitModelMs[1]),
                stat(updateMs[0]), stat(updateMs[1]), stat(updateModelMs[0]), stat(updateModelMs[1]));
    }

    /** Guard 2: a staged sync rewrote the snapshot, an unstaged one left it alone. */
    private static void assertSnapshotMoved(boolean staged, Path snap, FileTime before, VersionId version)
            throws IOException {
        assertFalse(Files.exists(snap.resolveSibling("state.snap.staged")), "a stage was left behind");
        FileTime after = Files.getLastModifiedTime(snap);
        if (staged) {
            assertNotEquals(before, after, "a staged sync did not rewrite state.snap (at " + version + ")");
        } else {
            assertEquals(before, after, "an unstaged sync rewrote state.snap (at " + version + ")");
        }
        assertTrue(Files.size(snap) > 0);
    }

    private static void retitle(XMIResource library, String id, String title) {
        library.getEObject(id).eSet(TITLE, title);
    }

    /** A library of {@code books} books in one Model node, shared as the workbench shares one. */
    private static Project seed(int books) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource resource = (XMIResource) mapper.newResourceSet(LIBRARY).createResource(URI.createURI("seed.xmi"));
        EObject library = EcoreUtil.create(LIBRARY_CLASS);
        resource.setID(library, "lib");
        resource.getContents().add(library);
        @SuppressWarnings("unchecked")
        EList<EObject> list = (EList<EObject>) library.eGet(BOOKS);
        for (int i = 0; i < books; i++) {
            EObject book = EcoreUtil.create(BOOK);
            book.eSet(TITLE, "title of b" + i);
            list.add(book);
            resource.setID(book, "b" + i);
        }
        return mapper.toStructuredProject(resource, "Library", LIBRARY.getNsURI());
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    @SuppressWarnings("unchecked")
    private static List<Long>[] lists(int n) {
        List<Long>[] out = new List[n];
        for (int i = 0; i < n; i++) {
            out[i] = new ArrayList<>();
        }
        return out;
    }

    /** "median [min-max] ms (n)". */
    private static String stat(List<Long> samples) {
        long[] sorted = samples.stream().mapToLong(Long::longValue).sorted().toArray();
        long median = sorted[sorted.length / 2];
        return String.format(Locale.ROOT, "%dms [%d-%d] n=%d", median, sorted[0], sorted[sorted.length - 1],
                sorted.length);
    }
}
