package com.humanfactor.emf.repository.it.client.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.BaseSnapshotStaging;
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
import com.humanfactor.emf.repository.operation.AbstractOperation;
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
 * <b>What staging the base snapshot costs a workbench sync on a large live model — journaled, copied whole, and not at
 * all.</b>
 *
 * <p>A space opened through the filesystem store stages each move of its base before the log moves. Until 2026-12-09
 * the stage was a copy of the whole base, taken on the model thread (in the workbench, the display thread) and streamed
 * to disk; on a 628,146-element live model that froze the window for about a second per sync. Since then the store
 * journals the move instead, as the operations that made it. This prices all three, at sizes up to Sonoteca's
 * element count, in one run so their ratios mean something.
 *
 * <h2>How</h2>
 * A library of {@code vellum.bench.books} books (comma-separated sizes; default 10,000 and 100,000) is shared as the
 * workbench shares one, checked out as a {@link StructuredEmfProject} and made durable through
 * {@link FilesystemWorkspaceStore}. Each round, each arm commits one retitle and takes one fast-forward update of
 * another user's retitle, the arms in rotated order so none always runs first. The full-copy arm reproduces the old
 * stage with a staging that refuses the delta. Before each journal sample the checkpoint is re-anchored outside the
 * timer, since the other arms leave the journal behind the live base. Model work runs inline through a runner that
 * times it: the time a display thread would be held. The copy and the forced write are also timed on their own.
 *
 * <h2>The guards</h2>
 * <ol>
 *   <li>Every commit committed and every update updated, so no arm is fast because it did nothing.</li>
 *   <li>Each sync did its own arm's work and no other's: the journal arm grew the journal, the full-copy arm wrote a
 *       copy, the empty arm wrote neither, and no sync of any arm rewrote the checkpoint.</li>
 *   <li>A reopen through the store after a journaled commit holds every element, carries that commit, and is at its
 *       version — so the journal being timed is one that rebuilds the base.</li>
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

        // Three arms in one run, so their ratios are worth reading (CLAUDE.md, Timing): the journal the store now
        // keeps, the full copy it kept until 2026-12-09 (reproduced below by FullCopyStaging, which does what the
        // store's full stage does: a copy on the model thread, then a forced stream write), and none at all.
        Path journal = Path.of(slot).resolve("state.journal");
        int arms = 3;
        String[] names = {"journal", "full copy", "none"};
        List<Long>[] commitMs = lists(arms);
        List<Long>[] commitModelMs = lists(arms);
        List<Long>[] updateMs = lists(arms);
        List<Long>[] updateModelMs = lists(arms);
        FullCopyStaging fullCopy = new FullCopyStaging(dir.resolve("full-copy.snap"));
        int edit = 0;
        // RETRY-POLICY: none, and this is not a retry loop. It is one client on a server nothing else writes to,
        // making one commit and taking one update per step; each must succeed the first time, and the assertions
        // below fail the run if one does not. The rounds are repetitions of a measurement, not attempts.
        for (int round = 0; round < rounds; round++) {
            for (int slotInRound = 0; slotInRound < arms; slotInRound++) {
                int arm = (round + slotInRound) % arms; // rotated, so no arm always runs first or last
                if (arm == 0) {
                    // Re-anchor the checkpoint at the current version, outside the timer: after a sample of another
                    // arm the journal is behind the live base, and the store would refuse to chain onto it and fall
                    // back to a full stage — which would be a full copy's cost reported as the journal's.
                    store.writeSnapshot(slot, project.copy(), space.baseVersion());
                    store.enableDurability(space, handle); // a fresh store staging, which rereads the chain
                } else {
                    space.stageBaseSnapshotsThrough(arm == 1 ? fullCopy : null);
                }

                // A commit of one local retitle.
                retitle(library, "b" + (edit % books), "mine " + edit);
                Disk before = Disk.of(snap, journal, fullCopy);
                model[0] = 0;
                t = System.nanoTime();
                CommitResult committed = controller.commit(LOG);
                commitMs[arm].add(ms(t));
                commitModelMs[arm].add(model[0] / 1_000_000);
                assertEquals(CommitResult.Status.COMMITTED, committed.status());
                before.assertOnlyArmMoved(arm, Disk.of(snap, journal, fullCopy), names[arm] + " commit");

                // A fast-forward update bringing in another user's retitle.
                String other = "b" + ((edit + books / 2) % books);
                service.commit(PROJECT, Branch.DEFAULT, new ChangePackage(List.of(new AttributeOperation(
                        ModelElementId.fromString(other), "title", null, "theirs " + edit)), LOG), LOG);
                before = Disk.of(snap, journal, fullCopy);
                model[0] = 0;
                recorder.suspend();
                t = System.nanoTime();
                UpdateResult updated;
                try {
                    updated = controller.update();
                } finally {
                    recorder.resume();
                }
                updateMs[arm].add(ms(t));
                updateModelMs[arm].add(model[0] / 1_000_000);
                assertEquals(UpdateResult.Status.UPDATED, updated.status());
                before.assertOnlyArmMoved(arm, Disk.of(snap, journal, fullCopy), names[arm] + " update");
                edit++;
            }
        }

        // Guard 3: journal the last sync, then prove the checkpoint and its journal rebuild the whole project.
        store.writeSnapshot(slot, project.copy(), space.baseVersion());
        store.enableDurability(space, handle);
        retitle(library, "b0", "final");
        assertEquals(CommitResult.Status.COMMITTED, controller.commit(LOG).status());
        assertTrue(Files.size(journal) > 0, "the last commit was journaled");
        VersionId last = space.baseVersion();
        space.close();
        t = System.nanoTime();
        ProjectSpace reopened = store.open(handle);
        long reopenMs = ms(t);
        assertEquals(last, reopened.baseVersion());
        assertEquals(elements, count(reopened.project()), "the checkpoint and journal are not the whole project");
        assertEquals("final", reopened.project().element(ModelElementId.fromString("b0")).getAttribute("title"),
                "the reopened base does not carry the journaled commit");
        reopened.close();

        StringBuilder report = new StringBuilder(String.format(Locale.ROOT,
                "BENCH books=%d elements=%d snapshotBytes=%d open=%dms reopen=%dms%n"
                        + "BENCH   copy  median %s   write+force median %s%n",
                books, elements, snapBytes, openMs, reopenMs, stat(copyMs), stat(writeMs)));
        for (int arm = 0; arm < arms; arm++) {
            report.append(String.format(Locale.ROOT,
                    "BENCH   %-9s commit %s  update %s   model-thread commit %s  update %s%n", names[arm],
                    stat(commitMs[arm]), stat(updateMs[arm]), stat(commitModelMs[arm]), stat(updateModelMs[arm])));
        }
        System.out.print(report);
    }

    /** The files a sync may touch, as sizes and times, so a guard can say which of them it touched. */
    private record Disk(FileTime snap, long journal, int fullCopies) {

        static Disk of(Path snap, Path journal, FullCopyStaging fullCopy) throws IOException {
            return new Disk(Files.getLastModifiedTime(snap), Files.exists(journal) ? Files.size(journal) : 0,
                    fullCopy.written);
        }

        /** Guard 2: each arm did its own work and none of the others'. */
        void assertOnlyArmMoved(int arm, Disk after, String what) {
            assertEquals(snap, after.snap, what + ": the checkpoint was rewritten during a sync");
            if (arm == 0) {
                assertTrue(after.journal > journal, what + ": nothing was journaled");
            } else {
                assertTrue(after.journal <= journal, what + ": an arm other than the journal journaled");
            }
            assertEquals(arm == 1 ? fullCopies + 1 : fullCopies, after.fullCopies, what + ": full copies written");
        }
    }

    /**
     * Staging as the store did it before the journal: refuse the delta, so the space takes a copy of the base on the
     * model thread, then stream it to a file and force it. Promotion was a rename, which is free next to the write,
     * so it is left out.
     */
    private static final class FullCopyStaging implements BaseSnapshotStaging {
        private final Path file;
        int written;

        FullCopyStaging(Path file) {
            this.file = file;
        }

        @Override public void stage(VersionId version, Project base, List<AbstractOperation> batch, String token) {
            try (FileOutputStream out = new FileOutputStream(file.toFile())) {
                WireCodec.writeProjectStream(base, out);
                out.getChannel().force(true);
                written++;
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Override public void promote(VersionId version) {
        }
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
