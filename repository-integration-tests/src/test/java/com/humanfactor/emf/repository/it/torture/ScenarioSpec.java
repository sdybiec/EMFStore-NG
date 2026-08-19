package com.humanfactor.emf.repository.it.torture;

/**
 * The configurable, seeded description of one torture run (design note §"Option 6 — the configurability
 * surface"). A single {@code seed} fixes the whole scenario: the schedule, the edit targets, everything — so a
 * run is reproducible and a failure is replayable from the seed alone.
 *
 * <p>This skeleton exposes the knobs the Tier-A spine needs; the fuller surface (op-type weights, merge/feature
 * policy, P(offline), P(crash), substrate tier) slots in here as the harness grows.
 *
 * @param clients         number of simulated users editing the same project
 * @param rounds          scheduler rounds; each round gives every actor one edit step (and maybe a sync)
 * @param editsPerRound   attribute edits an actor records per edit step
 * @param books           size of the seeded synthetic model (editable {@code Book} elements ≈ this)
 * @param syncProbability per edit step, the chance the actor also commits — below 1.0 an actor stays divergent
 *                        (the "offline" axis, modelled as deferred sync in this skeleton)
 * @param seed            the master seed; fixes the schedule and every edit target
 */
public record ScenarioSpec(int clients, int rounds, int editsPerRound, int books,
                           double syncProbability, long seed) {

    /** A small, fast, CI-friendly default: 4 users, 12 rounds, frequent-but-not-always sync. */
    public static ScenarioSpec defaults() {
        return new ScenarioSpec(4, 12, 6, 40, 0.6, 42L);
    }

    public ScenarioSpec withSeed(long newSeed) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, newSeed);
    }

    public ScenarioSpec withClients(int newClients) {
        return new ScenarioSpec(newClients, rounds, editsPerRound, books, syncProbability, seed);
    }

    public ScenarioSpec withRounds(int newRounds) {
        return new ScenarioSpec(clients, newRounds, editsPerRound, books, syncProbability, seed);
    }

    public ScenarioSpec withSyncProbability(double newSyncProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, newSyncProbability, seed);
    }
}
