package com.humanfactor.emf.repository.it.torture;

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
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Reproduction probe (gated: run with {@code -Dvellum.probe=true}) for design note finding <b>#2b — ordered
 * multi-valued convergence</b>. It searches for a concurrent interleaving of add / remove / <b>move</b> on an ordered
 * multi-reference (values from a tiny pool {@code {x, y}}, so duplicates arise) where two clients, after
 * commit-with-rebase and drain, do <b>not</b> converge to the server head — e.g. head {@code [x, x, x, y]} but a client
 * {@code [y, x, x, x]}: same multiset, different order.
 *
 * <p><b>Root cause.</b> The operations carry <b>absolute indices</b> ({@code add@i}, {@code move i→j}) recorded against
 * the client's local list; Vellum's operation-based rebase (reverse local → apply incoming → re-apply local) re-applies
 * them at those indices without <b>transforming</b> them against the concurrent inserts/moves that reshaped the list —
 * the problem operational transformation (OT) or a CRDT sequence (position identifiers instead of indices) solves.
 * Declaring the feature {@code unordered} via {@code FeatureConflictPolicy} does <b>not</b> help — it lowers conflict
 * severity in detection but does not canonicalize stored order, which is still compared with order-sensitive
 * {@code List.equals}. Distinct from finding #2a (the remove-inverse defect, fixed): here concurrent <em>adds/moves</em>
 * are the cause.
 *
 * <p><b>Why this is a search, not a fixed-seed unit test.</b> The divergence is <b>allocation-order dependent</b>: the
 * merge/conflict path keys operations by identity ({@code IdentityHashMap}), so whether a given interleaving diverges
 * can depend on the JVM's object-identity hashes — a Heisenbug. A single seed that diverges inside a long search often
 * <em>converges</em> when replayed in isolation. So this probe searches many interleavings and reports the first that
 * fails; it is gated off by default (it is a diagnosis tool, not a CI assertion). Two threads of a fix: (1) make the
 * merge fully deterministic (remove identity-order dependence), then (2) add index transformation (OT) or a CRDT
 * sequence so concurrent reordering converges.
 */
class OrderedListConvergenceKnownIssueTest {

    private static final String FEATURE = "refs";
    private static final ModelElementId E = ModelElementId.fromString("e");
    private static final ModelElementId[] POOL =
            {ModelElementId.fromString("x"), ModelElementId.fromString("y")};

    private record Client(String name, ProjectSpace space, SynchronizationController controller,
                          ApiChangeRecorder recorder, List<String> log) {}

    @Test
    @EnabledIfSystemProperty(named = "vellum.probe", matches = "true")
    void searchForaNonConvergingOrderedInterleaving() {
        for (int clients = 2; clients <= 3; clients++) {
            for (int rounds = 1; rounds <= 3; rounds++) {
                for (long seed = 0; seed < 5_000; seed++) {
                    String failure = runScenario(seed, clients, rounds);
                    if (failure != null) {
                        throw new AssertionError(
                                "diverged: clients=" + clients + " rounds=" + rounds + " seed=" + seed + "\n" + failure);
                    }
                }
            }
        }
        System.out.println("no divergence found (may still occur under different allocation order — see class doc)");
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
