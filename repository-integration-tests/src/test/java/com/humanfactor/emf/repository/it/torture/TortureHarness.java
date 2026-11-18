package com.humanfactor.emf.repository.it.torture;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.it.torture.EditGenerator.OpKind;
import com.humanfactor.emf.repository.it.torture.LogicalScheduler.Step;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.VersionId;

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
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wires the Tier-A spine together and runs one scenario end to end (design note §"Recommended shape"): share a
 * seeded model on one in-process server, check out N {@link ClientActor}s, execute the seeded
 * {@link LogicalScheduler} plan, drain everyone to a common head, and assert convergence with the
 * {@link ConvergenceOracle}. Everything is single-threaded, wall-clock-free, and a pure function of
 * {@link ScenarioSpec#seed()} — so a failure reproduces from the seed.
 */
final class TortureHarness {

    static final String PROJECT_ID = "torture";

    /** The seed-model share message — one place so Tier A (raw service) and Tier C (admin client) share identically. */
    static final LogMessage SEED_LOG =
            new LogMessage("seed", Instant.ofEpochSecond(1_000), "share seed model");

    /**
     * A small run summary (grows into the design note's per-run report / diagnostics trace).
     *
     * @param totalPowerCuts power cuts that actually fired, which is what makes the power-cut axis falsifiable: a run
     *                       can schedule cuts and trip none of them, and would then pass while testing nothing new
     * @param totalNodeDeaths server nodes that actually stopped mid-request; zero on every substrate but the JDBC
     *                       fleet, so a scenario asking for them elsewhere scores zero rather than passing quietly
     * @param totalLostAnswers commits whose answer went missing and were retried — the anti-vacuity witness for the
     *                       lost-answer axis, counted on the client because that is the side that cannot tell
     */
    /**
     * @param oppositeDecisions merge decisions graded only because the bidirectional opposite overlay was
     *     installed — the non-vacuity number for that dimension, since a run that never contends an opposite
     *     endpoint is green with the overlay and without it
     */
    record Result(int steps, int totalCommits, int totalRebases, int totalRecoveries, int totalPowerCuts,
                  int totalNodeDeaths, int totalLostAnswers, Map<OpKind, Integer> coverage,
                  int oppositeDecisions) {}

    /**
     * The wired-up state a scenario runs over: the <em>oracle</em> service (the backing {@link RepositoryService} the
     * {@link ConvergenceOracle} reads — the same JVM in every tier, even when actors reach it over the wire), the seeded
     * base {@link VersionId}, and the checked-out actors.
     */
    record Bootstrap(RepositoryService service, VersionId baseVersion, List<ClientActor> actors) {}

    private TortureHarness() {
    }

    static Result run(ScenarioSpec spec) throws Exception {
        Path durabilityRoot = spec.crashProbability() > 0
                ? Files.createTempDirectory("vellum-torture-") : null;
        try {
            return runIn(spec, durabilityRoot);
        } catch (AssertionError failure) {
            attachWriteSequences(failure, durabilityRoot);
            throw failure;
        } catch (RuntimeException failure) {
            attachWriteSequences(failure, durabilityRoot);
            throw failure;
        } finally {
            deleteRecursively(durabilityRoot);
        }
    }

    /**
     * Attaches each actor's durable write sequence to a failing scenario.
     *
     * <h2>Why the trace has to be joined here</h2>
     * {@link com.humanfactor.emf.repository.client.PowerLossLog} records every durable write and every simulated
     * cut, but the failures worth reading it for do <b>not</b> arrive as a {@code PowerLoss}: a duplicated commit
     * surfaces as the server's {@code ValidationException}, and lost work as the oracle's "did not converge",
     * both long after the cut that caused them. So the sequence was being recorded and then discarded with the
     * temp directory, which is the same shape as a check that runs and reports nowhere.
     *
     * <p>Written after three wrong hypotheses about the commit-token window in one sitting — an unforced header
     * write, and a batch-identity marker that proved inert. Each was deduced from one observation because the
     * order of durable writes around the cut was not visible. <b>When the sequence is the question, print the
     * sequence.</b>
     */
    private static void attachWriteSequences(Throwable failure, Path durabilityRoot) {
        if (durabilityRoot == null) {
            return;
        }
        StringBuilder report = new StringBuilder();
        try (Stream<Path> dirs = Files.list(durabilityRoot)) {
            for (Path dir : dirs.sorted().toList()) {
                List<String> trace = com.humanfactor.emf.repository.client.PowerLossLog.trace(dir);
                if (trace.isEmpty()) {
                    continue;
                }
                report.append("\n  ").append(dir.getFileName()).append(" durable writes:");
                for (String line : trace) {
                    report.append("\n    ").append(line);
                }
            }
        } catch (IOException unreadable) {
            report.append("\n  (could not read the durability root: ").append(unreadable).append(')');
        }
        if (report.length() > 0) {
            failure.addSuppressed(new IllegalStateException("durable write sequences at failure:" + report));
        }
    }

    /**
     * Builds the seeded base model, shares it, and checks out {@link ScenarioSpec#clients()} actors — the
     * substrate-agnostic setup shared by every tier. The two things that differ per substrate are passed in:
     * {@code share} publishes the seed model and returns its {@link VersionId} (Tier&nbsp;A shares on the raw service;
     * Tier&nbsp;C shares through an admin {@code RepositoryHttpClient} so the sharer owns the ACL), and {@code backendFor}
     * yields the {@link Backend} actor {@code i} talks to (the shared in-process service, or a per-actor HTTP client).
     * {@code oracle} is the backing {@link RepositoryService} the {@link ConvergenceOracle} later reads — always
     * in-JVM, even when actors reach it over the wire.
     */
    /**
     * Seeds the shared movable forest: {@code grove-0..N} holding every {@code sprig-0..M} under the generator's
     * containment feature.
     *
     * <p>All sprigs start in {@code grove-0} rather than spread across the groves, and that is the point: every
     * actor's checkout agrees on where a sprig lives, so two actors moving one sprig to different groves record
     * the <b>same</b> {@code oldParent} and differ only in the destination. That is exactly the disagreeing pair
     * — same key, different value — which the pairwise strategy grades HARD and the reservation engine must
     * agree with. Spreading them at seed time would leave the two actors disagreeing about the source as well,
     * which is a different and less interesting shape.
     */
    private static void seedSharedGrove(Project base) {
        for (int g = 0; g < EditGenerator.GROVE_COUNT; g++) {
            base.addElement(ModelElement.create(
                    ModelElementId.fromString(EditGenerator.GROVE_PREFIX + g), "Grove"));
        }
        ModelElement firstGrove = base.element(ModelElementId.fromString(EditGenerator.GROVE_PREFIX + 0));
        for (int s = 0; s < EditGenerator.SPRIG_COUNT; s++) {
            ModelElementId sprig = ModelElementId.fromString(EditGenerator.SPRIG_PREFIX + s);
            base.addElement(ModelElement.create(sprig, "Sprig"));
            firstGrove.references(EditGenerator.CONTAINMENT_FEATURE).add(sprig);
        }
    }

    static Bootstrap bootstrap(ScenarioSpec spec, Path durabilityRoot, RepositoryService oracle,
                               Function<Project, VersionId> share, IntFunction<Backend> backendFor) throws Exception {
        GutenbergFixture fixture = GutenbergFixture.small(spec.books());
        Project base = fixture.baseProject().copy();
        if (spec.adversarial()) {
            // Seed a small shared pool of dedicated, simple, deletable elements the generator targets for
            // delete-vs-reference and concurrent double-delete (see EditGenerator).
            for (int i = 0; i < EditGenerator.VICTIM_COUNT; i++) {
                base.addElement(ModelElement.create(ModelElementId.fromString(EditGenerator.VICTIM_PREFIX + i), "Victim"));
            }
            // A shared containment fixture, so two actors can move the SAME child. Every containment edge the
            // generator built until now was inside one actor's own creations, which made move-vs-move
            // unreachable by construction — the shape ReparentOperation exists for was the shape no workload
            // could produce. Groves and sprigs are deliberately NOT deletable and are never edit owners: the
            // one shared-element shape with a known open defect is a deletable element owning a containment
            // write, and reaching THAT through this fixture would replace a new finding with an old one.
            seedSharedGrove(base);
        }
        VersionId baseVersion = share.apply(base);

        List<ClientActor> actors = new ArrayList<>(spec.clients());
        for (int i = 0; i < spec.clients(); i++) {
            Path dir = durabilityRoot == null ? null : Files.createDirectories(durabilityRoot.resolve("c" + i));
            actors.add(ClientActor.checkout("c" + i, PROJECT_ID, lying(spec, backendFor.apply(i), i), i,
                    spec.clients(), spec.adversarial(), dir, spec.fineGrainedGate()));
        }
        return new Bootstrap(oracle, baseVersion, actors);
    }

    /**
     * Wraps {@code backend}'s endpoint so some commits succeed without the client hearing so — off unless the
     * scenario asks for it, and then tier-agnostic, because it decorates the endpoint rather than the substrate.
     *
     * <p>Applied here rather than inside {@link ClientActor} so every tier gets it from one place, and so the
     * actor stays a description of a user rather than of a network.
     */
    private static Backend lying(ScenarioSpec spec, Backend backend, int actor) {
        if (spec.lostAnswerProbability() <= 0) {
            return backend;
        }
        RepositoryEndpoint lying = new LyingEndpoint(backend.endpoint(), spec.lostAnswerProbability(),
                spec.seed() * 0x9E3779B97F4A7C15L + actor);
        return new Backend() {
            @Override public CheckoutResult checkout(String projectId) {
                return backend.checkout(projectId);
            }
            @Override public CheckoutResult checkoutVersion(String projectId, VersionId version) {
                return backend.checkoutVersion(projectId, version);
            }
            @Override public RepositoryEndpoint endpoint() {
                return lying;
            }
            @Override public boolean canKillNode() {
                return backend.canKillNode();
            }
            @Override public void armNodeDeath(int statements) {
                backend.armNodeDeath(statements);
            }
            @Override public void restartNode() {
                backend.restartNode();
            }
            @Override public boolean nodeDied() {
                return backend.nodeDied();
            }
        };
    }

    /**
     * Runs the single-threaded {@link LogicalScheduler} plan over an already-bootstrapped substrate, drains everyone to
     * a common head, and asserts convergence — the tier-agnostic body shared by Tier&nbsp;A ({@link #run}) and Tier&nbsp;C
     * ({@code HttpTortureRunner}). All stepping is wall-clock-free and a pure function of {@link ScenarioSpec#seed()}.
     */
    static Result runScheduled(ScenarioSpec spec, Bootstrap boot) {
        RepositoryService service = boot.service();
        VersionId baseVersion = boot.baseVersion();
        List<ClientActor> actors = boot.actors();

        // Deterministic clock: a monotonically increasing epoch second per sync, never Instant.now().
        long clock = 2_000;
        for (Step step : LogicalScheduler.plan(spec)) {
            ClientActor actor = actors.get(step.actor());
            switch (step.action()) {
                case EDIT -> {
                    actor.edit(spec.editsPerRound(), step.editSeed());
                    if (spec.fineGrainedGate()) {
                        actor.autoUpdate(); // a workbench's auto-update, between the user's edits
                    }
                }
                case SYNC -> actor.sync(new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "round sync"));
                // Crash + restart: replace the actor with one recovered from its durable pending log.
                case CRASH -> actors.set(step.actor(), actor.crashAndRecover());
                // Power cut: the same restart, but the machine stops partway through a durable write sequence rather
                // than between steps, so recovery starts from a state no line of code meant to leave behind.
                case POWER_CUT -> actors.set(step.actor(), actor.powerCut(step.editSeed(), spec.editsPerRound(),
                        new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "power cut")));
                // Node death: the machine on the other end stops mid-request and is restarted. Unlike the two
                // above, the actor object survives — it is the server that was replaced, so the actor stays put
                // and retries through whatever is now answering.
                case NODE_DEATH -> actor.nodeDeath(step.editSeed(),
                        new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "node death"));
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

        ConvergenceOracle.assertConverged(service, PROJECT_ID, baseVersion, actors);

        int commits = actors.stream().mapToInt(ClientActor::commits).sum();
        // Anti-vacuity, and it belongs HERE rather than in each test. Convergence is trivially true of a run that
        // committed nothing — every replica sits on the shared base, so the oracle agrees with itself and the run
        // is green. Every always-on test guards against that by asserting something of its own about the Result;
        // the gated soaks discard the Result entirely and assert nothing, so they were relying on an oracle that
        // cannot distinguish "everyone agreed after a hard workload" from "nobody did anything". Those are the
        // runs nobody watches — 50 seeds, unattended, in the slowest tier — which is exactly where the difference
        // matters and exactly where it would never have been noticed.
        //
        // The record above already applies this reasoning to the optional fault axes: a power cut that never fires
        // makes a run "pass while testing nothing new". It was applied to the three axes that are off by default
        // and not to the workload that is always on, because a workload that does nothing is not a configuration
        // anyone chose — it is a defect, and a defect is precisely what a guard is for.
        assertTrue(commits > 0, "the scenario committed nothing, so convergence is trivially true: "
                + "every replica is still on the shared base. spec=" + spec);
        int rebases = actors.stream().mapToInt(ClientActor::rebases).sum();
        int recoveries = actors.stream().mapToInt(ClientActor::recoveries).sum();
        int powerCuts = actors.stream().mapToInt(ClientActor::powerCuts).sum();
        int nodeDeaths = actors.stream().mapToInt(ClientActor::nodeDeaths).sum();
        int lostAnswers = actors.stream().mapToInt(ClientActor::lostAnswers).sum();
        Map<OpKind, Integer> coverage = new EnumMap<>(OpKind.class);
        for (ClientActor actor : actors) {
            actor.coverage().forEach((kind, n) -> coverage.merge(kind, n, Integer::sum));
        }
        // Release every durable log handle before the caller deletes the scratch tree: that delete is refused on
        // Windows while a handle is open, and free on Linux, so leaving them open is a portability bug that only
        // one platform reports (OpenHandleHygieneTest).
        for (ClientActor actor : actors) {
            actor.close();
        }
        return new Result(LogicalScheduler.plan(spec).size(), commits, rebases, recoveries, powerCuts,
                nodeDeaths, lostAnswers, coverage, ClientActor.oppositeDecisions());
    }

    private static Result runIn(ScenarioSpec spec, Path durabilityRoot) throws Exception {
        // Server: one in-process RepositoryService shared by every actor — no networking (design note §"The one
        // enabling fact"). The single-threaded scheduler never reads and writes it at once, so the in-memory provider
        // is safe here (the concurrency tier uses a thread-safe backend instead).
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        ClientActor.resetOppositeDecisions(); // the tally is per run, not per JVM
        ClientActor.resetAutoUpdateTallies();
        Bootstrap boot = bootstrap(spec, durabilityRoot, service,
                p -> service.share(PROJECT_ID, p, SEED_LOG).id(),
                i -> Backend.forService(service));
        return runScheduled(spec, boot);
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
