package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.fail;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Convergence regression for design-note finding <b>#2b — ordered multi-valued convergence with repeated values</b>.
 * It searches concurrent interleavings of add / remove / <b>move</b> on an ordered multi-reference whose values are
 * drawn from a tiny pool {@code {x, y}} — so the same value repeats in a single list — and asserts that after
 * commit-with-rebase and drain, <b>every</b> replica converges to the server head, order included.
 *
 * <p>This once diverged (head {@code [x, x, x, y]} but a replica {@code [y, x, x, x]}: same multiset, different order)
 * and was mistaken for a problem requiring operational transformation or a CRDT sequence. It was instead a chain of
 * bounded value-vs-index fidelity defects — a move op removing a value's first occurrence instead of the one at its
 * recorded {@code oldIndex}; canonization collapsing an {@code add v} / {@code remove v} pair whose indices disagree
 * (a reorder, not a no-op); and the incoming server span being canonized before it was applied (canonization is not
 * semantics-preserving on a span carrying rebased index-bearing ops). With those fixed, ordered lists with duplicates
 * converge under the existing operation-based rebase, and the outcome is deterministic (the merge under
 * {@link PreferLocalPolicy} rejects nothing, so object-identity iteration order never affects it). See the design note
 * for the full diagnosis.
 */
class OrderedListConvergenceTest {

    private static final String FEATURE = "refs";
    private static final ModelElementId E = ModelElementId.fromString("e");
    private static final ModelElementId[] POOL =
            {ModelElementId.fromString("x"), ModelElementId.fromString("y")};

    private record Client(String name, ProjectSpace space, SynchronizationController controller,
                          ApiChangeRecorder recorder, List<String> log) {}

    @Test
    void everyOrderedInterleavingConvergesToHead() {
        for (int clients = 2; clients <= 3; clients++) {
            for (int rounds = 1; rounds <= 3; rounds++) {
                for (long seed = 0; seed < 5_000; seed++) {
                    String failure = runScenario(seed, clients, rounds);
                    if (failure != null) {
                        fail("diverged: clients=" + clients + " rounds=" + rounds + " seed=" + seed + "\n" + failure);
                    }
                }
            }
        }
    }

    /** @return null if every replica converged to head, else a description of the divergence. */
    private String runScenario(long seed, int nClients, int rounds) {
        Random rnd = new Random(seed);
        InMemoryProject base = new InMemoryProject();
        base.addElement(ModelElement.create(E, "T"));
        base.addElement(ModelElement.create(POOL[0], "T"));
        base.addElement(ModelElement.create(POOL[1], "T"));
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("p", base, log("seed", 0));

        List<Client> clients = new ArrayList<>();
        for (int i = 0; i < nClients; i++) {
            clients.add(checkout(service, "c" + i));
        }

        long clock = 1;
        for (int round = 0; round < rounds; round++) {
            for (Client c : shuffle(clients, rnd)) {
                int ops = 1 + rnd.nextInt(2);
                for (int k = 0; k < ops; k++) {
                    applyRandomOp(c, rnd);
                }
                if (rnd.nextBoolean()) {
                    syncWithRebase(c, clock++);
                }
            }
        }
        for (Client c : clients) {
            syncWithRebase(c, clock++);
        }
        for (Client c : clients) {
            drain(c);
        }

        List<ModelElementId> head = service.checkout("p").project().element(E).references(FEATURE);
        boolean diverged = false;
        for (Client c : clients) {
            if (!c.space.project().element(E).references(FEATURE).equals(head)) {
                diverged = true;
            }
        }
        if (!diverged) {
            return null;
        }
        StringBuilder sb = new StringBuilder("head = ").append(names(head)).append('\n');
        for (Client c : clients) {
            sb.append(c.name).append(" = ").append(names(c.space.project().element(E).references(FEATURE)))
                    .append("   ops: ").append(c.log).append('\n');
        }
        return sb.toString();
    }

    private void applyRandomOp(Client c, Random rnd) {
        List<ModelElementId> ref = c.space.project().element(E).references(FEATURE);
        int size = ref.size();
        int choice = rnd.nextInt(3);
        if (size == 0 || choice == 0) {
            ModelElementId v = POOL[rnd.nextInt(POOL.length)];
            int idx = rnd.nextInt(size + 1);
            c.recorder.addToReference(E, FEATURE, idx, List.of(v));
            c.log.add("add " + v.value() + "@" + idx);
        } else if (choice == 1) {
            int idx = rnd.nextInt(size);
            c.recorder.removeFromReference(E, FEATURE, ref.get(idx));
            c.log.add("rm@" + idx);
        } else {
            int from = rnd.nextInt(size);
            int to = rnd.nextInt(size);
            c.recorder.moveReference(E, FEATURE, ref.get(from), to);
            c.log.add("mv " + from + "->" + to);
        }
    }

    private void syncWithRebase(Client c, long clock) {
        for (int attempt = 0; attempt < 16; attempt++) {
            CommitResult r = c.controller.commit(log(c.name, clock));
            if (r.status() == CommitResult.Status.COMMITTED || r.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                return;
            }
            c.controller.update(new PreferLocalPolicy());
        }
    }

    private void drain(Client c) {
        for (int attempt = 0; attempt < 16; attempt++) {
            if (c.controller.update().status() == UpdateResult.Status.UP_TO_DATE) {
                return;
            }
        }
    }

    private Client checkout(RepositoryService service, String name) {
        CheckoutResult co = service.checkout("p");
        ProjectSpace space = new ProjectSpace("p", co.project(), co.version());
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        return new Client(name, space, controller, recorder, new ArrayList<>());
    }

    private static List<Client> shuffle(List<Client> in, Random rnd) {
        List<Client> out = new ArrayList<>(in);
        for (int i = out.size() - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            Client t = out.get(i);
            out.set(i, out.get(j));
            out.set(j, t);
        }
        return out;
    }

    private static List<String> names(List<ModelElementId> ids) {
        List<String> out = new ArrayList<>();
        for (ModelElementId id : ids) {
            out.add(id.value());
        }
        return out;
    }

    private static LogMessage log(String who, long t) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000 + t), "op");
    }
}
