package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.it.torture.EditGenerator.OpKind;
import com.humanfactor.emf.repository.it.torture.LogicalScheduler.Step;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Version;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

/**
 * Wires the Tier-A spine together and runs one scenario end to end (design note §"Recommended shape"): share a
 * seeded model on one in-process server, check out N {@link ClientActor}s, execute the seeded
 * {@link LogicalScheduler} plan, drain everyone to a common head, and assert convergence with the
 * {@link ConvergenceOracle}. Everything is single-threaded, wall-clock-free, and a pure function of
 * {@link ScenarioSpec#seed()} — so a failure reproduces from the seed.
 */
final class TortureHarness {

    static final String PROJECT_ID = "torture";

    /** A small run summary (grows into the design note's per-run report / diagnostics trace). */
    record Result(int steps, int totalCommits, int totalRebases, int totalRecoveries, Map<OpKind, Integer> coverage) {}

    /** The wired-up state a scenario runs over: the shared server, the seeded base version, and the checked-out actors. */
    record Bootstrap(RepositoryService service, Version baseVersion, List<ClientActor> actors) {}

    private TortureHarness() {
    }

    static Result run(ScenarioSpec spec) throws Exception {
        Path durabilityRoot = spec.crashProbability() > 0
                ? Files.createTempDirectory("vellum-torture-") : null;
        try {
            return runIn(spec, durabilityRoot);
        } finally {
            deleteRecursively(durabilityRoot);
        }
    }

    /**
     * Shares a seeded model on {@code service} and checks out {@link ScenarioSpec#clients()} actors against it — the
     * substrate-agnostic setup shared by the single-threaded {@link #run} and the real-thread {@link BarrierRunner}.
     * The caller supplies the server so the concurrency tier can pick a thread-safe backend (the in-memory provider's
     * reads are unsynchronized, safe only for the single-threaded scheduler).
     */
    static Bootstrap bootstrap(ScenarioSpec spec, Path durabilityRoot, RepositoryService service) throws Exception {
        GutenbergFixture fixture = GutenbergFixture.small(spec.books());
        Project base = fixture.baseProject().copy();
        if (spec.adversarial()) {
            // Seed a small shared pool of dedicated, simple, deletable elements the generator targets for
            // delete-vs-reference and concurrent double-delete (see EditGenerator).
            for (int i = 0; i < EditGenerator.VICTIM_COUNT; i++) {
                base.addElement(ModelElement.create(ModelElementId.fromString(EditGenerator.VICTIM_PREFIX + i), "Victim"));
            }
        }
        Version baseVersion = service.share(PROJECT_ID, base,
                new LogMessage("seed", Instant.ofEpochSecond(1_000), "share seed model"));

        // One lock shared by every actor makes each client↔server round-trip atomic against the others, so a client's
        // multi-call rebase sees a consistent snapshot — the atomic-request semantics a real single server gives over
        // the wire. Uncontended (a no-op) under the single-threaded scheduler; the point of it is BarrierRunner.
        Lock server = new ReentrantLock();
        List<ClientActor> actors = new ArrayList<>(spec.clients());
        for (int i = 0; i < spec.clients(); i++) {
            Path dir = durabilityRoot == null ? null : Files.createDirectories(durabilityRoot.resolve("c" + i));
            actors.add(ClientActor.checkout("c" + i, PROJECT_ID, service, i, spec.clients(), spec.adversarial(), dir, server));
        }
        return new Bootstrap(service, baseVersion, actors);
    }

    private static Result runIn(ScenarioSpec spec, Path durabilityRoot) throws Exception {
        // Server: one in-process RepositoryService shared by every actor — no networking (design note §"The one
        // enabling fact"). The single-threaded scheduler never reads and writes it at once, so the in-memory provider
        // is safe here (the concurrency tier uses a thread-safe backend instead).
        Bootstrap boot = bootstrap(spec, durabilityRoot, new RepositoryService(new InMemoryPersistenceProvider()));
        RepositoryService service = boot.service();
        Version baseVersion = boot.baseVersion();
        List<ClientActor> actors = boot.actors();

        // Deterministic clock: a monotonically increasing epoch second per sync, never Instant.now().
        long clock = 2_000;
        for (Step step : LogicalScheduler.plan(spec)) {
            ClientActor actor = actors.get(step.actor());
            switch (step.action()) {
                case EDIT -> actor.edit(spec.editsPerRound(), step.editSeed());
                case SYNC -> actor.sync(new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "round sync"));
                // Crash + restart: replace the actor with one recovered from its durable pending log.
                case CRASH -> actors.set(step.actor(), actor.crashAndRecover());
            }
        }

        // Final drain: commit any still-divergent (deferred/"offline") actor, rebasing onto head, then pull
        // everyone forward to the single common head so the oracle can compare.
        for (ClientActor actor : actors) {
            actor.sync(new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "final sync"));
        }
        for (ClientActor actor : actors) {
            actor.drainToHead();
        }

        ConvergenceOracle.assertConverged(service, PROJECT_ID, baseVersion.id(), actors);

        int commits = actors.stream().mapToInt(ClientActor::commits).sum();
        int rebases = actors.stream().mapToInt(ClientActor::rebases).sum();
        int recoveries = actors.stream().mapToInt(ClientActor::recoveries).sum();
        Map<OpKind, Integer> coverage = new EnumMap<>(OpKind.class);
        for (ClientActor actor : actors) {
            actor.coverage().forEach((kind, n) -> coverage.merge(kind, n, Integer::sum));
        }
        return new Result(LogicalScheduler.plan(spec).size(), commits, rebases, recoveries, coverage);
    }

    /** Best-effort recursive delete of a scenario's durability scratch tree (deepest paths first). */
    private static void deleteRecursively(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
