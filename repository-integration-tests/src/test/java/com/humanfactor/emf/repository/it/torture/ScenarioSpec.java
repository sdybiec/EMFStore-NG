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
 * @param powerCutProbability given a crash step, the chance it is a <b>power cut</b> rather than a clean close:
 *                        instead of quitting between logical steps, the actor keeps working with its pending log
 *                        armed to stop existing partway through a durable write sequence (see
 *                        {@code ClientActor#powerCut}). Only meaningful when {@code crashProbability > 0}; at
 *                        {@code 0.0} no extra draw is made, so a plan is byte-identical to one from before this
 *                        axis existed.
 * @param nodeDeathProbability per edit step, the chance the actor's <b>server</b> stops mid-request and is
 *                        restarted. The client-side faults are the actor doing something to itself; this is the
 *                        machine on the other end going away while its neighbours carry on, so it is meaningful
 *                        only on a substrate that has more than one ({@code Backend.canKillNode}) — elsewhere the
 *                        step is a no-op and the run's tally says so. {@code 0.0} makes no extra draw, so a plan
 *                        is byte-identical to one from before this axis existed.
 * @param lostAnswerProbability per commit, the chance the client never learns what happened to it — half the time
 *                        because the request never arrived, half because it arrived, <b>committed</b>, and the
 *                        answer was thrown away. The second half is the one the idempotency token exists for and
 *                        the one no other axis produces: a client stopped mid-write and a server stopped
 *                        mid-commit both leave the client able to work out where it stands, and this does not.
 *                        Tier-agnostic, since it decorates the endpoint rather than a substrate.
 */
public record ScenarioSpec(int clients, int rounds, int editsPerRound, int books,
                           double syncProbability, long seed, boolean adversarial, double crashProbability,
                           double powerCutProbability, double nodeDeathProbability,
                           double lostAnswerProbability, boolean fineGrainedGate) {

    /** A small, fast, CI-friendly default: 4 users, 12 rounds, frequent-but-not-always sync, non-adversarial. */
    public static ScenarioSpec defaults() {
        return new ScenarioSpec(4, 12, 6, 40, 0.6, 42L, false, 0.0, 0.0, 0.0, 0.0, false);
    }

    public ScenarioSpec withSeed(long newSeed) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, newSeed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withClients(int newClients) {
        return new ScenarioSpec(newClients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withRounds(int newRounds) {
        return new ScenarioSpec(clients, newRounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withEditsPerRound(int newEditsPerRound) {
        return new ScenarioSpec(clients, rounds, newEditsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withSyncProbability(double newSyncProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, newSyncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withAdversarial(boolean newAdversarial) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, newAdversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    public ScenarioSpec withCrashProbability(double newCrashProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                newCrashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    /**
     * Turns crash steps into power cuts with probability {@code newPowerCutProbability}.
     *
     * <p>Has no effect on its own: a power cut is a <em>flavour</em> of the crash step, so it needs
     * {@link #withCrashProbability} above zero to have anything to flavour — which is also what enables durability
     * at all, and a power cut without a durable log is not a fault, it is nothing.
     */
    public ScenarioSpec withPowerCutProbability(double newPowerCutProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, newPowerCutProbability, nodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    /**
     * Kills the actor's server node, mid-request, with probability {@code newNodeDeathProbability} per edit step.
     *
     * <p>Independent of the crash and power-cut axes rather than a flavour of them: those are the client failing,
     * this is the server failing, and a run can want either, both, or a run in which a client crashes while its
     * node is down. Only the JDBC fleet has nodes to kill; elsewhere it is a no-op, which the tally exposes.
     */
    public ScenarioSpec withNodeDeathProbability(double newNodeDeathProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, newNodeDeathProbability, lostAnswerProbability, fineGrainedGate);
    }

    /**
     * Makes a commit's answer go missing with probability {@code newLostAnswerProbability}.
     *
     * <p>Unlike the crash and node-death axes this needs no substrate support — it decorates the endpoint, so it
     * works on every tier including the in-process one. Half its faults land after the server has committed, which
     * is the case the idempotency token exists for and the one a client cannot tell from the harmless half.
     */
    /**
     * The update gate a workbench uses once its editors show the live model (the shared-model work's F1/F2): the
     * fine-grained gate and the merger driven by one reservation-backed detector, so an incoming change that touches
     * nothing an actor has pending is applied under its pending edits instead of forcing a merge. With it, every edit
     * step is followed by the auto-update a workbench makes ({@code ClientActor#autoUpdate}): a plain update, and the
     * merge only when the gate reports a conflict. Off by default, which keeps every existing scenario's gate.
     */
    public ScenarioSpec withFineGrainedGate(boolean newFineGrainedGate) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, lostAnswerProbability, newFineGrainedGate);
    }

    public ScenarioSpec withLostAnswerProbability(double newLostAnswerProbability) {
        return new ScenarioSpec(clients, rounds, editsPerRound, books, syncProbability, seed, adversarial,
                crashProbability, powerCutProbability, nodeDeathProbability, newLostAnswerProbability, fineGrainedGate);
    }
}
