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
 * What a merge costs on the overlay against in place, on a large live model, in one run (design note
 * {@code metamodel-aware-merging.md}, §4.3: "the first build step is a benchmark of overlay plus diff against today's
 * in-place merge on the large model").
 *
 * <p>One live replica with a pending retitle takes an update that brings another user's retitle of a different book,
 * through a policy, so the merge runs; then it commits, untimed, to clear the batch. The two arms alternate inside
 * each round, which arm goes first rotating, and the switch is a system property the controller reads per merge, so
 * the same JVM, model and server serve both. Timed: the whole update, and the part of it on the model thread. After
 * every update the replica must equal head plus its pending edit by digest — the arms are only comparable if both
 * produced the same result.
 *
 * <p>Gated on {@code vellum.bench}, like the other benchmarks. Sizes from {@code vellum.bench.books}.
 */
class OverlayMergeBenchmarkTest {

    private static final LogMessage LOG = new LogMessage("bench", Instant.EPOCH, "edit");
    private static final String PROJECT = "overlay-bench";

    @Test
    @EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
    void overlayAgainstInPlaceOnALiveModel() {
        int rounds = Integer.getInteger("vellum.bench.rounds", 5);
        String was = System.getProperty("vellum.mergeOverlay");
        try {
            for (String size : System.getProperty("vellum.bench.books", "10000,100000").split(",")) {
                measure(Integer.parseInt(size.trim()), rounds);
            }
        } finally {
            if (was == null) {
                System.clearProperty("vellum.mergeOverlay");
            } else {
                System.setProperty("vellum.mergeOverlay", was);
            }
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

        String[] names = {"in place", "overlay"};
        List<List<Long>> updateMs = List.of(new ArrayList<>(), new ArrayList<>());
        List<List<Long>> modelMs = List.of(new ArrayList<>(), new ArrayList<>());
        int edit = 0;
        // RETRY-POLICY: none, and this is not a retry loop. One replica and the server, nothing else writing: each
        // update merges the one commit made just before it, and each commit lands first time or the run fails.
        for (int round = 0; round < rounds; round++) {
            for (int slot = 0; slot < 2; slot++) {
                int arm = (round + slot) % 2;
                System.setProperty("vellum.mergeOverlay", Boolean.toString(arm == 1));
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
                updateMs.get(arm).add(ms(t));
                modelMs.get(arm).add(model[0] / 1_000_000);
                assertEquals(UpdateResult.Status.MERGED, updated.status(), names[arm]);
                assertEquals(other.equals("b" + (edit % books)) ? "mine " + edit : "theirs " + edit,
                        library.getEObject(other).eGet(TITLE), names[arm] + ": the incoming retitle landed");

                CommitResult committed = controller.commit(LOG);
                assertEquals(CommitResult.Status.COMMITTED, committed.status(), names[arm]);
                assertEquals(ProjectDigest.of(service.checkout(PROJECT).project()), ProjectDigest.of(project.copy()),
                        names[arm] + ": the replica is head after the commit");
                edit++;
            }
        }
        StringBuilder report = new StringBuilder(String.format(Locale.ROOT,
                "BENCH overlay books=%d elements=%d rounds=%d%n", books, elements, rounds));
        for (int arm = 0; arm < 2; arm++) {
            report.append(String.format(Locale.ROOT, "BENCH   %-8s merging update %s   model thread %s%n",
                    names[arm], stat(updateMs.get(arm)), stat(modelMs.get(arm))));
        }
        System.out.print(report);
    }
}
