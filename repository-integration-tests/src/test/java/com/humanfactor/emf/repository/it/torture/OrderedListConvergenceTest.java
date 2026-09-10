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
import com.humanfactor.emf.repository.operation.MAttributeMoveOperation;
import com.humanfactor.emf.repository.operation.MultiAttributeOperation;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Convergence regression for design-note finding <b>#2b — ordered multi-valued convergence with repeated values</b>.
 * It searches concurrent interleavings of add / remove / <b>move</b> on an ordered multi-valued <b>attribute</b> whose
 * values are drawn from a tiny pool {@code {x, y}} — so the same value repeats in a single list — and asserts that
 * after commit-with-rebase and drain, <b>every</b> replica converges to the server head, order included.
 *
 * <p>A multi-valued attribute is the feature type that carries repeated values: an EMF attribute may be declared
 * non-unique, so its list has bag semantics. (References are unique — they cannot repeat a target — so the same-value
 * story for references is set-union convergence, covered by {@link SameValueAddConvergenceTest}.) The value-vs-index
 * fidelity that makes duplicates converge is the shared operation-algebra machinery both feature types run on.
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

    private static final String FEATURE = "keywords"; // a non-unique multi-valued attribute (bag semantics)
    private static final ModelElementId E = ModelElementId.fromString("e");
    private static final String[] POOL = {"x", "y"};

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
        base.addElement(ModelElement.create(E, "T")); // the owner; attribute values are plain scalars, not elements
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

        List<Object> head = service.checkout("p").project().element(E).attributeValues(FEATURE);
        boolean diverged = false;
        for (Client c : clients) {
            if (!c.space.project().element(E).attributeValues(FEATURE).equals(head)) {
                diverged = true;
            }
        }
        if (!diverged) {
            return null;
        }
        StringBuilder sb = new StringBuilder("head = ").append(names(head)).append('\n');
        for (Client c : clients) {
            sb.append(c.name).append(" = ").append(names(c.space.project().element(E).attributeValues(FEATURE)))
                    .append("   ops: ").append(c.log).append('\n');
        }
        return sb.toString();
    }

    private void applyRandomOp(Client c, Random rnd) {
        List<Object> list = c.space.project().element(E).attributeValues(FEATURE);
        int size = list.size();
        int choice = rnd.nextInt(3);
        if (size == 0 || choice == 0) {
            String v = POOL[rnd.nextInt(POOL.length)];
            int idx = rnd.nextInt(size + 1);
            applyAndRecord(c, new MultiAttributeOperation(E, FEATURE, true, idx, List.of(v)));
            c.log.add("add " + v + "@" + idx);
        } else if (choice == 1) {
            int idx = rnd.nextInt(size);
            applyAndRecord(c, new MultiAttributeOperation(E, FEATURE, false, idx, List.of(list.get(idx))));
            c.log.add("rm@" + idx);
        } else {
            int from = rnd.nextInt(size);
            int to = rnd.nextInt(size);
            applyAndRecord(c, new MAttributeMoveOperation(E, FEATURE, list.get(from), from, to));
            c.log.add("mv " + from + "->" + to);
        }
    }

    /** Applies an operation to a client's working copy and records it on its pending list (the recorder's own path). */
    private void applyAndRecord(Client c, com.humanfactor.emf.repository.operation.AbstractOperation op) {
        op.apply(c.space.project());
        c.space.record(op);
    }

    /**
     * Commit, rebasing onto head on rejection.
     *
     * <p><b>No backoff, deliberately.</b> This scenario is a single-threaded simulation of concurrency: the clients
     * are interleaved by {@code shuffle} on one thread, so head cannot move while this loop is running and a
     * rejection is answered by exactly one rebase. A wait here would buy nothing and would multiply across
     * 5,000 seeds &times; 3 round-counts &times; 2 client-counts, turning a fast deterministic search into an
     * overnight one. Contrast {@code ClientActor.trySync}, which is driven by real threads off a barrier and does
     * wait.
     *
     * <p>The attempt cap is a stuck-detector, not a retry budget — hence the throw. It previously fell out of the
     * loop and returned normally, which silently left this client's edit uncommitted; the divergence assertion
     * downstream then failed with a confusing report about mismatched lists rather than the true cause, which is
     * that the commit never landed.
     */
    private void syncWithRebase(Client c, long clock) {
        // RETRY-POLICY: none, because the clients are interleaved on one thread by shuffle(), so head cannot move
        // under this loop. A backoff would buy nothing and would multiply across 30,000 scenarios.
        for (int attempt = 0; attempt < 16; attempt++) {
            CommitResult r = c.controller.commit(log(c.name, clock));
            if (r.status() == CommitResult.Status.COMMITTED || r.status() == CommitResult.Status.NOTHING_TO_COMMIT) {
                return;
            }
            c.controller.update(new PreferLocalPolicy());
        }
        throw new IllegalStateException(c.name + " did not converge in 16 rebases on a single-threaded scenario, "
                + "where head cannot move underneath it — so this is a rebase that fails to make progress, not "
                + "contention. Ops: " + c.log);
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

    private static List<String> names(List<Object> values) {
        List<String> out = new ArrayList<>();
        for (Object v : values) {
            out.add(String.valueOf(v));
        }
        return out;
    }

    private static LogMessage log(String who, long t) {
        return new LogMessage(who, Instant.ofEpochSecond(1_000 + t), "op");
    }
}
