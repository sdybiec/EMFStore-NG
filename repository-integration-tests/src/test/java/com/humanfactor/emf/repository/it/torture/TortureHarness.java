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

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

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
    record Result(int steps, int totalCommits, int totalRebases, Map<OpKind, Integer> coverage) {}

    private TortureHarness() {
    }

    static Result run(ScenarioSpec spec) throws Exception {
        // Server: one in-process RepositoryService shared by every actor — no networking (design note §"The one
        // enabling fact"). Seed it with a synthetic Gutenberg library.
        GutenbergFixture fixture = GutenbergFixture.small(spec.books());
        Project base = fixture.baseProject().copy();
        if (spec.adversarial()) {
            // Seed a small shared pool of dedicated, simple, deletable elements the generator targets for
            // delete-vs-reference and concurrent double-delete (see EditGenerator).
            for (int i = 0; i < EditGenerator.VICTIM_COUNT; i++) {
                base.addElement(ModelElement.create(ModelElementId.fromString(EditGenerator.VICTIM_PREFIX + i), "Victim"));
            }
        }
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        Version baseVersion = service.share(PROJECT_ID, base,
                new LogMessage("seed", Instant.ofEpochSecond(1_000), "share seed model"));

        List<ClientActor> actors = new ArrayList<>(spec.clients());
        for (int i = 0; i < spec.clients(); i++) {
            actors.add(ClientActor.checkout("c" + i, PROJECT_ID, service, i, spec.clients(), spec.adversarial()));
        }

        // Deterministic clock: a monotonically increasing epoch second per sync, never Instant.now().
        long clock = 2_000;
        for (Step step : LogicalScheduler.plan(spec)) {
            ClientActor actor = actors.get(step.actor());
            switch (step.action()) {
                case EDIT -> actor.edit(spec.editsPerRound(), step.editSeed());
                case SYNC -> actor.sync(new LogMessage(actor.name(), Instant.ofEpochSecond(clock++), "round sync"));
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
        Map<OpKind, Integer> coverage = new EnumMap<>(OpKind.class);
        for (ClientActor actor : actors) {
            actor.coverage().forEach((kind, n) -> coverage.merge(kind, n, Integer::sum));
        }
        return new Result(LogicalScheduler.plan(spec).size(), commits, rebases, coverage);
    }
}
