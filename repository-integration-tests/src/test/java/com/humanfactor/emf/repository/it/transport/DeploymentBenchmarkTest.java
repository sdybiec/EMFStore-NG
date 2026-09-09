package com.humanfactor.emf.repository.it.transport;

import com.humanfactor.emf.repository.transport.hessian.client.HessianRpcClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.transport.hessian.server.TransformedHessianServer;
import com.humanfactor.emf.repository.transport.hessian.server.VellumHessianServlet;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import com.caucho.hessian.server.HessianSkeleton;

import org.eclipse.transformer.Transformer;
import org.eclipse.transformer.cli.JakartaTransformerCLI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A concurrent load benchmark comparing the two Jetty 12 deployments of the Hessian RPC endpoint:
 * {@link JettyHessianServer} (the {@link VellumHessianServlet} wrapping {@code HessianSkeleton}
 * directly) versus {@link TransformedHessianServer} (Caucho's own transformer-ported
 * {@code HessianServlet}, behind the surgical child-first classloader). Both dispatch onto the same
 * skeleton, so this quantifies the overhead — if any — of Caucho's servlet layer and the classloader
 * indirection under load.
 *
 * <p>Not part of the normal suite (it takes seconds and pins every core). Run it explicitly:
 * <pre>mvn -q test -Dtest=DeploymentBenchmarkTest -Dvellum.bench=true</pre>
 * Tunable: {@code -Dvellum.bench.threads}, {@code .warmup}, {@code .headOfOps}, {@code .getChangesOps}.
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class DeploymentBenchmarkTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final ModelElementId author = ModelElementId.fromString("author");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1700, 42), "seed");

    private static final String SKELETON = "VellumHessianServlet (skeleton)";
    private static final String TRANSFORMED = "Caucho HessianServlet (transformed)";

    private final int threads = Integer.getInteger("vellum.bench.threads", 16);
    private final int rounds = Integer.getInteger("vellum.bench.rounds", 5);
    private final int headOfOps = Integer.getInteger("vellum.bench.headOfOps", 15_000);
    private final int getChangesOps = Integer.getInteger("vellum.bench.getChangesOps", 2_000);
    // Size of the committed change set that getChanges() returns — the bulk payload under test.
    private final int changeSetOps = Integer.getInteger("vellum.bench.changeSetOps", 1_500);

    private record Workload(String name, int warmup, int iters,
                            java.util.function.Consumer<RepositoryEndpoint> call) {}

    @Test
    void benchmarkBothDeployments(@TempDir Path work) throws Exception {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        VersionId base = service.share("proj", bookProject(), log).id();
        // A large committed change set, so getChanges() returns a bulk payload — where change-set
        // serialization (and the untyped-collection decode fix) actually shows up end to end.
        VersionId head = service.commit("proj", Branch.DEFAULT, base,
                new ChangePackage(largeChangeSet(changeSetOps), log), log, "alice").id();
        Path transformedJar = transformHessianToJakarta(work.resolve("hessian-jakarta.jar"));

        // Both servers run at once (distinct ephemeral ports) so neither pays a cold-JVM penalty the
        // other avoids; we warm both, then measure across interleaved rounds and report the median.
        JettyHessianServer skeletonServer = new JettyHessianServer(service, 0).start();
        TransformedHessianServer cauchoServer =
                new TransformedHessianServer(service, 0, transformedJar).start();
        try {
            RepositoryEndpoint skeletonClient = new HessianRpcClient(
                    URI.create("http://localhost:" + skeletonServer.port() + JettyHessianServer.RPC_PATH));
            RepositoryEndpoint cauchoClient = new HessianRpcClient(
                    URI.create("http://localhost:" + cauchoServer.port() + TransformedHessianServer.RPC_PATH));

            List<Workload> workloads = List.of(
                    new Workload("headOf", 20_000, headOfOps, c -> c.headOf("proj", Branch.DEFAULT)),
                    new Workload("getChanges(" + changeSetOps + " ops)", 1_500, getChangesOps,
                            c -> c.getChanges("proj", base, head)));

            // Warm up both deployments and all workloads before any measurement.
            for (Workload w : workloads) {
                runConcurrently(w.warmup(), i -> w.call().accept(skeletonClient));
                runConcurrently(w.warmup(), i -> w.call().accept(cauchoClient));
            }

            List<Result> results = new ArrayList<>();
            for (Workload w : workloads) {
                results.add(median(measureRounds(SKELETON, w, skeletonClient)));
                results.add(median(measureRounds(TRANSFORMED, w, cauchoClient)));
            }
            printReport(results);
            assertNeitherDeploymentCollapses(results);
        } finally {
            cauchoServer.stop();
            skeletonServer.stop();
        }
    }

    /** Measures {@link #rounds} timed rounds of one workload against one deployment. */
    private List<Result> measureRounds(String deployment, Workload w, RepositoryEndpoint client)
            throws InterruptedException {
        List<Result> perRound = new ArrayList<>();
        for (int r = 0; r < rounds; r++) {
            long[] latencies = new long[w.iters()];
            long wallStart = System.nanoTime();
            runConcurrently(w.iters(), index -> {
                long t0 = System.nanoTime();
                w.call().accept(client);
                latencies[index] = System.nanoTime() - t0;
            });
            double wallSeconds = (System.nanoTime() - wallStart) / 1e9;
            Arrays.sort(latencies);
            perRound.add(new Result(deployment, w.name(), w.iters(), threads, wallSeconds,
                    w.iters() / wallSeconds, latencies));
        }
        return perRound;
    }

    /** The median round by throughput — robust to a single slow round (GC, scheduler). */
    private static Result median(List<Result> rounds) {
        List<Result> byThroughput = new ArrayList<>(rounds);
        byThroughput.sort((a, b) -> Double.compare(a.throughput(), b.throughput()));
        return byThroughput.get(byThroughput.size() / 2);
    }

    /**
     * The two deployments dispatch through the same skeleton, so their throughput should track within
     * measurement noise. This is a deliberately loose guard (0.4×): it never flakes on ordinary variance
     * but fails loudly on an order-of-magnitude regression — e.g. a classloader bug that reloads classes
     * per request, or a serializer factory rebuilt on every call.
     */
    private static void assertNeitherDeploymentCollapses(List<Result> results) {
        for (Result skeleton : results) {
            if (!skeleton.deployment().equals(SKELETON)) {
                continue;
            }
            Result transformed = results.stream()
                    .filter(r -> r.deployment().equals(TRANSFORMED) && r.workload().equals(skeleton.workload()))
                    .findFirst().orElseThrow();
            double ratio = transformed.throughput() / skeleton.throughput();
            if (ratio < 0.4 || ratio > 2.5) {
                throw new AssertionError(String.format(
                        "%s: transformed vs skeleton throughput ratio %.2f is outside [0.4, 2.5] — "
                                + "a real regression, not noise (%.0f vs %.0f ops/sec)",
                        skeleton.workload(), ratio, transformed.throughput(), skeleton.throughput()));
            }
        }
    }

    // ---- concurrency helpers ---------------------------------------------------

    private interface IndexedTask {
        void run(int index);
    }

    private void runConcurrently(int totalOps, IndexedTask task) throws InterruptedException {
        Thread[] pool = new Thread[threads];
        AtomicInteger next = new AtomicInteger(0);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Throwable> failures = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            pool[t] = new Thread(() -> {
                ready.countDown();
                try {
                    go.await();
                    for (int i = next.getAndIncrement(); i < totalOps; i = next.getAndIncrement()) {
                        task.run(i);
                    }
                } catch (Throwable e) {
                    synchronized (failures) {
                        failures.add(e);
                    }
                }
            });
            pool[t].start();
        }
        ready.await();
        go.countDown();
        for (Thread thread : pool) {
            thread.join();
        }
        if (!failures.isEmpty()) {
            // Say what failed in the message, not only in the cause. This benchmark fails rarely and only under a
            // full reactor -- once in three gated runs, never in four isolated ones -- so an occurrence is a thing
            // you get to observe, not reproduce, and "benchmark worker failed" spends it. Surefire's one-line
            // summary is what a person reads first, and it carried nothing. Every failure is summarised rather
            // than the first, because N threads failing the same way and one thread failing differently are
            // different diagnoses and the count is what tells them apart.
            StringBuilder detail = new StringBuilder("benchmark worker failed: ")
                    .append(failures.size()).append(" of ").append(threads).append(" worker(s)");
            synchronized (failures) {
                for (Throwable failure : failures) {
                    detail.append("\n  ").append(describe(failure));
                }
            }
            throw new AssertionError(detail.toString(), failures.get(0));
        }
    }

    /** One line per failure: the exception chain's types and messages, which is what names a cause. */
    private static String describe(Throwable failure) {
        StringBuilder chain = new StringBuilder();
        for (Throwable t = failure; t != null && chain.length() < 400; t = t.getCause()) {
            if (chain.length() > 0) {
                chain.append(" <- ");
            }
            chain.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
            if (t.getCause() == t) {
                break;
            }
        }
        StackTraceElement[] trace = failure.getStackTrace();
        for (StackTraceElement frame : trace) {
            if (frame.getClassName().startsWith("com.humanfactor.")) {
                chain.append("  at ").append(frame); // the first frame that is ours, which is where to look
                break;
            }
        }
        return chain.toString();
    }

    // ---- reporting -------------------------------------------------------------

    private record Result(String deployment, String workload, int ops, int threads, double seconds,
                          double throughput, long[] sortedLatenciesNs) {
        double p(double pct) {
            int i = (int) Math.ceil(pct / 100.0 * sortedLatenciesNs.length) - 1;
            return sortedLatenciesNs[Math.max(0, Math.min(sortedLatenciesNs.length - 1, i))] / 1e6;
        }

        double meanMs() {
            long sum = 0;
            for (long v : sortedLatenciesNs) {
                sum += v;
            }
            return sum / (double) sortedLatenciesNs.length / 1e6;
        }
    }

    private void printReport(List<Result> results) {
        StringBuilder sb = new StringBuilder();
        sb.append("\n=== Jetty deployment benchmark (")
                .append(threads).append(" threads, ")
                .append(Runtime.getRuntime().availableProcessors()).append(" cores) ===\n");
        sb.append(String.format("%-38s %-22s %10s %10s %9s %9s %9s %9s%n",
                "deployment", "workload", "ops", "ops/sec", "mean ms", "p50 ms", "p95 ms", "p99 ms"));
        for (Result r : results) {
            sb.append(String.format("%-38s %-22s %10d %10.0f %9.3f %9.3f %9.3f %9.3f%n",
                    r.deployment(), r.workload(), r.ops(), r.throughput(),
                    r.meanMs(), r.p(50), r.p(95), r.p(99)));
        }
        appendRelativeDeltas(sb, results);
        System.out.println(sb);
    }

    /** Per-workload throughput ratio of the transformed deployment relative to the skeleton one. */
    private void appendRelativeDeltas(StringBuilder sb, List<Result> results) {
        sb.append("\nrelative (transformed vs skeleton, higher ops/sec is better):\n");
        for (Result baseline : results) {
            if (!baseline.deployment().startsWith("Vellum")) {
                continue;
            }
            for (Result other : results) {
                if (other.deployment().startsWith("Caucho") && other.workload().equals(baseline.workload())) {
                    double ratio = other.throughput() / baseline.throughput();
                    sb.append(String.format("  %-22s  %.1f%% throughput (%.3f vs %.3f ms p50)%n",
                            baseline.workload(), ratio * 100, other.p(50), baseline.p(50)));
                }
            }
        }
    }

    // ---- fixtures --------------------------------------------------------------

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    /**
     * A large, committable change set: create {@code author} once, then tile independent,
     * non-conflicting operations (distinct feature names) across the full taxonomy — attribute sets,
     * single/multi references, and composites — so {@code getChanges()} returns a bulk,
     * collection-bearing payload (the multi-reference and composite ops carry the {@code List.of}
     * collections the decode fix targets).
     */
    private List<AbstractOperation> largeChangeSet(int n) {
        ModelElement ada = ModelElement.create(author, "Author");
        ada.setAttribute("name", "Ada");
        List<AbstractOperation> out = new ArrayList<>(n);
        out.add(new CreateDeleteOperation(ada, false)); // author exists for the references below
        for (int i = 0; out.size() < n; i++) {
            out.add(new AttributeOperation(book, "attr" + i, null, "v" + i));
            if (out.size() < n) {
                out.add(new SingleReferenceOperation(book, "ref" + i, null, author));
            }
            if (out.size() < n) {
                out.add(new MultiReferenceOperation(book, "multi" + i, true, 0, List.of(author)));
            }
            if (out.size() < n) {
                out.add(new CompositeOperation(List.of(
                        new AttributeOperation(book, "cf" + i, null, "x"),
                        new AttributeOperation(book, "cf" + i, "x", "y"))));
            }
        }
        return out;
    }

    private static Path transformHessianToJakarta(Path out) throws Exception {
        Path hessianJar = Path.of(HessianSkeleton.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        ByteArrayOutputStream quiet = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(quiet, true, StandardCharsets.UTF_8)) {
            Transformer.ResultCode rc = new JakartaTransformerCLI(
                    sink, sink, hessianJar.toString(), out.toString(), "-o").run();
            if (rc != Transformer.ResultCode.SUCCESS_RC) {
                throw new IllegalStateException("transform failed: " + quiet.toString(StandardCharsets.UTF_8));
            }
        }
        return out;
    }
}
