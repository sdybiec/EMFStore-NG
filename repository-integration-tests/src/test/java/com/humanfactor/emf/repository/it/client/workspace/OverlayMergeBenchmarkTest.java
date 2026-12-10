package com.humanfactor.emf.repository.it.client.workspace;

import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.LIBRARY;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.TITLE;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.count;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.ms;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.seed;
import static com.humanfactor.emf.repository.it.client.workspace.BenchLibrary.stat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.StructuredEmfProject;
import com.humanfactor.emf.repository.drift.ProjectDigest;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * What a merging update costs on a large live model (design note {@code metamodel-aware-merging.md}, §4.3).
 *
 * <p>One live replica with a pending retitle takes an update that brings another user's retitle of a different book,
 * through a policy, so the merge runs on its overlay and lands as a diff; then it commits, untimed, to clear the batch.
 * Timed: the whole update, and the part of it on the model thread. After every commit the replica must equal head.
 *
 * <p>Until the in-place merge was removed this ran it as a second arm, alternating, and the two came out within each
 * other's spread (ledger, 2026-12-10): 103 against 115 ms at 100,000 books, 1,387 against 1,319 ms at 628,146. Both
 * spent about 1.3 s on the model thread at the large size, a cost they shared and nobody has attributed.
 *
 * <p>Gated on {@code vellum.bench}, like the other benchmarks. Sizes from {@code vellum.bench.books}.
 */
class OverlayMergeBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "edit");
    private static final String PROJECT = "overlay-bench";

    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void aMergingUpdateOnALiveModel() {
        int rounds = Integer.getInteger("vellum.bench.rounds", 5);
        for (String size : System.getProperty("vellum.bench.books", "10000,100000").split(",")) {
            measure(Integer.parseInt(size.trim()), rounds);
        }
    }

    private void measure(int books, int rounds) {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share(PROJECT, seed(books), LOG);
        CheckoutResult checkout = service.checkout(PROJECT);
        StructuredEmfProject project = StructuredEmfProject.of(checkout.project(), List.of(LIBRARY));
        XMIResource library = project.resourceFor(LIBRARY);
        int elements = count(project);
        ProjectSpace space = new ProjectSpace(PROJECT, project, checkout.version());
        long[] model = {0};
        space.useModelThread(work -> {
            long start = System.nanoTime();
            work.run();
            model[0] += System.nanoTime() - start;
        });
        NotificationChangeRecorder recorder = new NotificationChangeRecorder(library);
        recorder.install(() -> space);
        SynchronizationController controller = new SynchronizationController(service, space);

        List<Long> updateMs = new ArrayList<>();
        List<Long> modelMs = new ArrayList<>();
        // RETRY-POLICY: none, and this is not a retry loop. One replica and the server, nothing else writing: each
        // update merges the one commit made just before it, and each commit lands first time or the run fails.
        for (int edit = 0; edit < rounds; edit++) {
            library.getEObject("b" + (edit % books)).eSet(TITLE, "mine " + edit);
            String other = "b" + ((edit + books / 2) % books);
            service.commit(PROJECT, Branch.DEFAULT, new ChangePackage(List.of(new AttributeOperation(
                    ModelElementId.fromString(other), "title", null, "theirs " + edit)), LOG), LOG);

            model[0] = 0;
            recorder.suspend();
            long t = System.nanoTime();
            UpdateResult updated;
            try {
                updated = controller.update(new PreferLocalPolicy());
            } finally {
                recorder.resume();
            }
            updateMs.add(ms(t));
            modelMs.add(model[0] / 1_000_000);
            assertEquals(UpdateResult.Status.MERGED, updated.status());
            assertEquals("theirs " + edit, library.getEObject(other).eGet(TITLE), "the incoming retitle landed");

            CommitResult committed = controller.commit(LOG);
            assertEquals(CommitResult.Status.COMMITTED, committed.status());
            assertEquals(ProjectDigest.of(service.checkout(PROJECT).project()), ProjectDigest.of(project.copy()),
                    "the replica is head after the commit");
        }
        String report = String.format(Locale.ROOT,
                "BENCH overlay books=%d elements=%d rounds=%d%n"
                        + "BENCH   merging update %s   model thread %s%n",
                books, elements, rounds, stat(updateMs), stat(modelMs));
        System.out.print(report);
    }
}
