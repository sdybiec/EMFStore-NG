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
 * @param adversarial     when true the generator drives cross-element integrity conflicts — actors delete and
 *                        reference a small shared pool of deletable elements, so concurrent runs produce
 *                        delete-vs-reference and double-delete collisions that the merge must reconcile
 * @param crashProbability per edit step, the chance the actor crashes and restarts — its {@link ProjectSpace} is
 *                        discarded and rebuilt from its durable pending log (durability is enabled iff this is
 *                        {@code > 0}). A recovered actor must still converge, so this exercises the offline
 *                        crash-recovery path end to end. {@code 0.0} keeps the run in memory only.
 */
public record ScenarioSpec(int clients, int rounds, int editsPerRound, int books,
                           double syncProbability, long seed, boolean adversarial, double crashProbability) {

    /** A small, fast, CI-friendly default: 4 users, 12 rounds, frequent-but-not-always sync, non-adversarial. */
    public static ScenarioSpec defaults() {
        return new ScenarioSpec(4, 12, 6, 40, 0.6, 42L, false, 0.0);
    }

    public ScenarioSpec withSeed(long newSeed) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, newSeed, adversarial,
                crashProbability);
    }

    public ScenarioSpec withClients(int newClients) {
        return new ScenarioSpec(newClients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability);
    }

    public ScenarioSpec withRounds(int newRounds) {
        return new ScenarioSpec(clients, newRounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability);
    }

    public ScenarioSpec withEditsPerRound(int newEditsPerRound) {
        return new ScenarioSpec(clients, rounds, newEditsPerRound, books, syncProbability, seed, adversarial,
                crashProbability);
    }

    public ScenarioSpec withSyncProbability(double newSyncProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, newSyncProbability, seed, adversarial,
                crashProbability);
    }

    public ScenarioSpec withAdversarial(boolean newAdversarial) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, newAdversarial,
                crashProbability);
    }

    public ScenarioSpec withCrashProbability(double newCrashProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                newCrashProbability);
    }
}
