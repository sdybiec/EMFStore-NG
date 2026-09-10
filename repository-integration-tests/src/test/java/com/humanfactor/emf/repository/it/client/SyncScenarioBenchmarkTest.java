package com.humanfactor.emf.repository.it.client;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.it.emf.GutenbergModel;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.quota.InMemoryBranchQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.FineGrainedConflictDetection;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Server / sync-side performance scenarios (phase 3), against a real Extended Library model where it
 * matters ({@link GutenbergModel}). Four workloads, each a common way a Vellum deployment is stressed:
 *
 * <ul>
 *   <li><b>large checkout</b> — materializing a big model into a client, as model size scales.</li>
 *   <li><b>contended commit</b> — N clients committing to one branch: optimistic reject → update →
 *       retry, measuring effective commit throughput and the retry tax.</li>
 *   <li><b>secured commit</b> — the per-commit overhead of routing through {@link SecuredRepositoryService}
 *       (session resolve + authorization + the commit-quota reserve/confirm stack) vs the raw service.</li>
 *   <li><b>merge</b> — the CPU cost of an operation-based merge ({@code update} with a
 *       {@link PreferLocalPolicy} and fine-grained conflict detection) when two clients diverge.</li>
 * </ul>
 *
 * Opt-in: {@code mvn -q test -Dtest=SyncScenarioBenchmarkTest -Dvellum.bench=true}. Tunables:
 * {@code -Dvellum.bench.modelBooks} (1000), {@code .concThreads} (8), {@code .securedCommits} (2000),
 * {@code .mergeIters} (100), {@code .mergeOps} (100).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class SyncScenarioBenchmarkTest {

    private final int modelBooks = Integer.getInteger("vellum.bench.modelBooks", 1_000);
    private final int checkoutIters = Integer.getInteger("vellum.bench.checkoutIters", 30);
    private final int concThreads = Integer.getInteger("vellum.bench.concThreads", 8);
    private final int concCommits = Integer.getInteger("vellum.bench.concCommits", 100);
    private final int securedCommits = Integer.getInteger("vellum.bench.securedCommits", 2_000);
    private final int securedOps = Integer.getInteger("vellum.bench.securedOps", 10);
    private final int mergeIters = Integer.getInteger("vellum.bench.mergeIters", 100);
    private final int mergeElements = Integer.getInteger("vellum.bench.mergeElements", 300);
    private final int mergeOps = Integer.getInteger("vellum.bench.mergeOps", 100);

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "scenario");

    private Project baseProject;
    private int elementCount;

    @BeforeEach
    void loadModel() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        URI ecoreUri = URI.createFileURI(Path.of(getClass().getResource("/models/library.ecore").toURI())
                .toAbsolutePath().toString());
        EPackage pkg = mapper.loadMetamodel(rs, ecoreUri).get(0);
        XMIResource model = GutenbergModel.generate(pkg, rs, URI.createFileURI("gutenberg.xmi"), modelBooks);
        baseProject = mapper.toProject(model);
        elementCount = count(baseProject);
    }

    @Test
    void benchmarkSyncScenarios() {
        System.out.printf("%n=== Sync scenarios (model %,d elements, %d cores) ===%n",
                elementCount, Runtime.getRuntime().availableProcessors());
        largeCheckout();
        contendedCommit();
        securedCommitOverhead();
        mergeCost();
    }

    // ---- 1. large checkout -----------------------------------------------------

    private void largeCheckout() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        service.share("g", baseProject.copy(), log);
        for (int i = 0; i < 5; i++) {
            service.checkout("g"); // warmup
        }
        long[] times = new long[checkoutIters];
        for (int i = 0; i < checkoutIters; i++) {
            times[i] = time(() -> service.checkout("g"));
        }
        Arrays.sort(times);
        System.out.printf("large checkout (%,d-element model):%n", elementCount);
        System.out.printf("  materialize %8.2f ms   (%,.0f elements/s;  p50 %.2f  p95 %.2f ms)%n",
                meanMs(times), elementCount / (meanMs(times) / 1e3), ms(pct(times, 50)), ms(pct(times, 95)));
    }

    // ---- 2. contended commit (optimistic reject + retry) -----------------------

    /**
     * The stuck-detector on the contended-commit retry — not a retry budget, and this loop deliberately does not
     * back off.
     *
     * <p>Same reasoning as the constant of this name in {@code EndToEndScenarioBenchmarkTest}, and recorded in both
     * places because the two are read separately: the fleet benchmarks measure how well-behaved clients fare under
     * contention, where a spinning client changes the answer by holding resources; this one measures the raw cost
     * of a stale-base rejection and rebase, where the retry is the instrument rather than the subject and a
     * backoff would mostly measure the sleep. A handful of threads on disjoint elements is what keeps that honest.
     */
    private static final int SPIN_GUARD = 10_000;

    private void contendedCommit() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        RepositoryEndpoint endpoint = serialized(service); // one-lock server: reads+writes atomic per project
        InMemoryProject project = new InMemoryProject();
        for (int t = 0; t < concThreads; t++) {
            project.addElement(ModelElement.create(ModelElementId.fromString("e" + t), "Book"));
        }
        VersionId base = service.share("c", project, log).id();

        AtomicInteger commits = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        AtomicInteger exhausted = new AtomicInteger();
        long wall = runThreads(concThreads, t -> {
            ProjectSpace ps = new ProjectSpace("c", project.copy(), base);
            SynchronizationController ctrl = new SynchronizationController(endpoint, ps, Branch.DEFAULT,
                    new FineGrainedConflictDetection(), "t" + t);
            ModelElementId mine = ModelElementId.fromString("e" + t); // disjoint element per thread
            ApiChangeRecorder recorder = new ApiChangeRecorder();
            recorder.install(ps);
            for (int i = 0; i < concCommits; i++) {
                recorder.setAttribute(mine, "f", "v" + i); // overwrite one feature → constant-size element
                // RETRY-POLICY: immediate, deliberately — see SPIN_GUARD. Measuring the raw cost of a stale-base
                // rejection and rebase, where the retry is the instrument rather than the subject, so a backoff
                // would mostly measure the sleep. Safe at this width: few threads, disjoint elements.
                CommitResult result = ctrl.commit(log);
                int guard = 0;
                while (result.status() == CommitResult.Status.REJECTED && guard++ < SPIN_GUARD) {
                    if (ctrl.update().isConflict()) {
                        conflicted.incrementAndGet();
                        break; // disjoint edits should never conflict; bail rather than spin
                    }
                    retries.incrementAndGet();
                    result = ctrl.commit(log);
                }
                if (guard >= SPIN_GUARD) {
                    exhausted.incrementAndGet();
                }
                if (result.status() == CommitResult.Status.COMMITTED) {
                    commits.incrementAndGet();
                }
            }
        });
        double seconds = wall / 1e9;
        System.out.printf("contended commit (%d threads to 1 branch, %,d commits each):%n",
                concThreads, concCommits);
        System.out.printf("  %,d commits in %.2fs  (%,.0f commits/s;  %,d retries, %.2f per commit)%n",
                commits.get(), seconds, commits.get() / seconds, retries.get(),
                retries.get() / (double) Math.max(1, commits.get()));
        assertEquals(concThreads * concCommits, commits.get(),
                "every commit should eventually succeed. " + exhausted.get() + " spun out the " + SPIN_GUARD
                        + "-attempt guard and " + conflicted.get() + " bailed on a hard conflict — the two mean "
                        + "opposite things, and a bare count of commits cannot tell them apart");
    }

    // ---- 3. secured-commit overhead --------------------------------------------

    private void securedCommitOverhead() {
        warmCommitPaths(); // JIT both paths before timing
        int rounds = 5;
        double[] rawRates = new double[rounds];
        double[] securedRates = new double[rounds];
        for (int r = 0; r < rounds; r++) { // interleave + median so GC/JIT noise doesn't bias either path
            rawRates[r] = measureRawCommits();
            securedRates[r] = measureSecuredCommits();
        }
        double rawRate = median(rawRates);
        double securedRate = median(securedRates);
        System.out.printf("secured-commit overhead (%,d commits of %d ops, median of %d rounds):%n",
                securedCommits, securedOps, rounds);
        System.out.printf("  raw RepositoryService       %,10.0f commits/s%n", rawRate);
        System.out.printf("  SecuredRepositoryService    %,10.0f commits/s   (%+.0f%% vs raw: authz + quota stack)%n",
                securedRate, (rawRate / securedRate - 1) * 100);
        assertTrue(securedRate > 0);
    }

    private double measureRawCommits() {
        RepositoryService raw = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = raw.share("r", oneBook(), log).id();
        long t0 = System.nanoTime();
        for (int i = 0; i < securedCommits; i++) {
            base = raw.commit("r", Branch.DEFAULT, base, ops(i), log, "owner").id();
        }
        return securedCommits / ((System.nanoTime() - t0) / 1e9);
    }

    private double measureSecuredCommits() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(Long.MAX_VALUE / 2))
                .withProjectQuota(InMemoryProjectQuota.ofMaxOperations(Long.MAX_VALUE / 2))
                .withBranchQuota(InMemoryBranchQuota.ofMaxOperations(Long.MAX_VALUE / 2));
        SessionId alice = sessions.login(new Credentials("alice", "pw")).id();
        VersionId base = secured.share(alice, "s", oneBook(), log).id();
        long t0 = System.nanoTime();
        for (int i = 0; i < securedCommits; i++) {
            base = secured.commit(alice, "s", Branch.DEFAULT, base, ops(i), log).id();
        }
        return securedCommits / ((System.nanoTime() - t0) / 1e9);
    }

    private static double median(double[] values) {
        double[] copy = values.clone();
        Arrays.sort(copy);
        return copy[copy.length / 2];
    }

    /** Exercises the raw and secured commit paths once so both are JIT-compiled before measurement. */
    private void warmCommitPaths() {
        int warm = Math.min(securedCommits, 500);
        RepositoryService raw = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId rb = raw.share("wr", oneBook(), log).id();
        for (int i = 0; i < warm; i++) {
            rb = raw.commit("wr", Branch.DEFAULT, rb, ops(i), log, "owner").id();
        }
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("w", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy())
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(Long.MAX_VALUE / 2))
                .withProjectQuota(InMemoryProjectQuota.ofMaxOperations(Long.MAX_VALUE / 2))
                .withBranchQuota(InMemoryBranchQuota.ofMaxOperations(Long.MAX_VALUE / 2));
        SessionId w = sessions.login(new Credentials("w", "pw")).id();
        VersionId sb = secured.share(w, "ws", oneBook(), log).id();
        for (int i = 0; i < warm; i++) {
            sb = secured.commit(w, "ws", Branch.DEFAULT, sb, ops(i), log).id();
        }
    }

    // ---- 4. merge cost ---------------------------------------------------------

    private void mergeCost() {
        for (int i = 0; i < 10; i++) {
            oneMerge(); // warmup
        }
        long[] times = new long[mergeIters];
        for (int i = 0; i < mergeIters; i++) {
            times[i] = oneMerge();
        }
        Arrays.sort(times);
        System.out.printf("merge (%,d overlapping ops each side, %,d-element project):%n",
                mergeOps, mergeElements);
        System.out.printf("  update+merge %8.3f ms   (%,.0f merges/s;  p50 %.3f  p95 %.3f ms)%n",
                meanMs(times), 1e9 / mean(times), ms(pct(times, 50)), ms(pct(times, 95)));
    }

    /** One diverge-then-merge: A commits title edits, B has page edits, B merges A in. Returns merge ns. */
    private long oneMerge() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share("m", books(mergeElements), log).id();

        ProjectSpace psA = new ProjectSpace("m", books(mergeElements), base);
        ApiChangeRecorder ra = new ApiChangeRecorder();
        ra.install(psA);
        edit(ra, "title", "A", mergeOps);
        new SynchronizationController(service, psA).commit(log); // advances head

        ProjectSpace psB = new ProjectSpace("m", books(mergeElements), base);
        ApiChangeRecorder rb = new ApiChangeRecorder();
        rb.install(psB);
        edit(rb, "pages", "B", mergeOps); // same elements, different feature → soft conflicts, mergeable
        SynchronizationController ctrlB = new SynchronizationController(service, psB, Branch.DEFAULT,
                new FineGrainedConflictDetection(), "B");

        long[] result = new long[1];
        result[0] = time(() -> {
            UpdateResult r = ctrlB.update(new PreferLocalPolicy());
            if (r.status() != UpdateResult.Status.MERGED) {
                throw new IllegalStateException("expected MERGED, got " + r.status());
            }
        });
        return result[0];
    }

    // ---- fixtures / helpers ----------------------------------------------------

    // A fixed set of features overwritten each iteration, so the element does not grow — every commit is
    // the same constant cost regardless of how many have gone before (otherwise the loop's tail dominates).
    private ChangePackage ops(int iteration) {
        List<AbstractOperation> list = new ArrayList<>(securedOps);
        for (int j = 0; j < securedOps; j++) {
            list.add(new AttributeOperation(ModelElementId.fromString("b0"), "f" + j, null, "v" + iteration));
        }
        return new ChangePackage(list, log);
    }

    private void edit(ApiChangeRecorder recorder, String feature, String prefix, int count) {
        for (int i = 0; i < count; i++) {
            recorder.setAttribute(ModelElementId.fromString("b" + i), feature, prefix + i);
        }
    }

    private InMemoryProject oneBook() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(ModelElementId.fromString("b0"), "Book"));
        return p;
    }

    private InMemoryProject books(int n) {
        InMemoryProject p = new InMemoryProject();
        for (int i = 0; i < n; i++) {
            ModelElement book = ModelElement.create(ModelElementId.fromString("b" + i), "Book");
            book.setAttribute("title", "T" + i);
            book.setAttribute("pages", 100 + i);
            p.addElement(book);
        }
        return p;
    }

    /** Wraps the service so every call is atomic per project — a single-lock server, race-free to read. */
    private static RepositoryEndpoint serialized(RepositoryService service) {
        return new RepositoryEndpoint() {
            @Override
            public synchronized com.humanfactor.emf.repository.version.Version commit(String projectId,
                    String branch, VersionId expectedBase, ChangePackage cp, LogMessage log, String owner) {
                return service.commit(projectId, branch, expectedBase, cp, log, owner);
            }

            @Override
            public synchronized VersionId headOf(String projectId, String branch) {
                return service.headOf(projectId, branch);
            }

            @Override
            public synchronized List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
                return service.getChanges(projectId, from, to);
            }

            @Override
            public synchronized LockToken acquireLock(String projectId, String owner) {
                return service.acquireLock(projectId, owner);
            }

            @Override
            public synchronized void releaseLock(String projectId, LockToken token) {
                service.releaseLock(projectId, token);
            }
        };
    }

    private static long runThreads(int n, java.util.function.IntConsumer body) {
        Thread[] pool = new Thread[n];
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> failures = new ArrayList<>();
        for (int t = 0; t < n; t++) {
            int id = t;
            pool[t] = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    body.accept(id);
                } catch (Throwable e) {
                    synchronized (failures) {
                        failures.add(e);
                    }
                }
            });
            pool[t].start();
        }
        try {
            ready.await();
            long start = System.nanoTime();
            go.countDown();
            for (Thread thread : pool) {
                thread.join();
            }
            if (!failures.isEmpty()) {
                throw new AssertionError("worker failed", failures.get(0));
            }
            return System.nanoTime() - start;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static int count(Project project) {
        int n = 0;
        for (ModelElementId ignored : project.elementIds()) {
            n++;
        }
        return n;
    }

    private static long time(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return System.nanoTime() - t;
    }

    private static double mean(long[] ns) {
        long sum = 0;
        for (long v : ns) {
            sum += v;
        }
        return sum / (double) ns.length;
    }

    private static double meanMs(long[] ns) {
        return mean(ns) / 1e6;
    }

    private static long pct(long[] sorted, double p) {
        int i = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, i))];
    }

    private static double ms(long ns) {
        return ns / 1e6;
    }
}
