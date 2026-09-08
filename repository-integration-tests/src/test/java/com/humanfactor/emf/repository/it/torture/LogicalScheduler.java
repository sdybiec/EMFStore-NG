package com.humanfactor.emf.repository.it.torture;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The deterministic, seeded interleaving of client steps (design note §"Option 3 — the concurrency &amp; interleaving
 * model", sub-option 3a). {@link #plan(ScenarioSpec)} is a <b>pure function of the seed</b>: it returns the whole
 * schedule up front as a flat list of {@link Step}s. That is what makes a run reproducible, <em>replayable</em>, and
 * <em>shrinkable</em>: the seed alone replays a plan, and {@link TortureShrinker} minimizes a failing
 * {@link ScenarioSpec} by reducing its dimensions while the failure still reproduces.
 *
 * <p>Each round visits the actors in a seed-shuffled order (so no actor is perpetually first to the head); every actor
 * gets one {@link Action#EDIT}, and with {@link ScenarioSpec#syncProbability()} also a {@link Action#SYNC}. An actor
 * that draws no sync accumulates pending across rounds — the deferred-sync stand-in for going offline.
 */
final class LogicalScheduler {

    /**
     * What an actor does at a step.
     *
     * <p>{@link #CRASH} and {@link #POWER_CUT} are two different faults, not two settings of one. A crash is a clean
     * {@code ProjectSpace.close()} between logical steps — the application quit. A power cut arms the durable log to
     * stop existing partway through a write sequence, so the process disappears <em>inside</em> a canonize, a commit
     * trim, or a header update. Only the second can land in the windows where the durable state is momentarily not a
     * state the code ever intended to leave behind.
     *
     * <p>{@link #NODE_DEATH} is neither: both of those are the client failing, and this is the machine on the
     * other end failing while its neighbours carry on. Only a substrate with more than one node can produce it
     * (see {@code Backend.canKillNode}), which is why it is a separate draw rather than a third crash flavour.
     */
    enum Action { EDIT, SYNC, CRASH, POWER_CUT, NODE_DEATH }

    /**
     * One scheduled step.
     *
     * @param actor    index into the actor list
     * @param action   what the actor does
     * @param editSeed a per-step seed for the edit mix (unused for {@code SYNC}); derived from the master seed so the
     *                 targets are reproducible without threading a counter through the actor
     */
    record Step(int actor, Action action, long editSeed) {}

    private LogicalScheduler() {
    }

    static List<Step> plan(ScenarioSpec spec) {
        Random rnd = new Random(spec.seed());
        List<Step> steps = new ArrayList<>();
        for (int round = 0; round < spec.rounds(); round++) {
            for (int actor : shuffledOrder(spec.clients(), rnd)) {
                steps.add(new Step(actor, Action.EDIT, rnd.nextLong()));
                if (rnd.nextDouble() < spec.syncProbability()) {
                    steps.add(new Step(actor, Action.SYNC, 0L));
                }
                // Guarded so the draw is skipped entirely when crashes are off — a non-crash plan is byte-identical to
                // before this axis existed. A crash after a (possible) sync recovers whatever pending survived.
                if (spec.crashProbability() > 0 && rnd.nextDouble() < spec.crashProbability()) {
                    // The flavour draw is itself guarded, so a plan with power cuts off consumes exactly the random
                    // numbers it consumed before this axis existed and replays byte-identically from its seed.
                    boolean cut = spec.powerCutProbability() > 0
                            && rnd.nextDouble() < spec.powerCutProbability();
                    steps.add(new Step(actor, cut ? Action.POWER_CUT : Action.CRASH, cut ? rnd.nextLong() : 0L));
                }
                // Independent of the crash draw: the server failing is not a flavour of the client failing, and a
                // scenario may want a node to go down under an actor that is perfectly healthy. Guarded the same
                // way, so a plan without the axis consumes the same random numbers it always did.
                if (spec.nodeDeathProbability() > 0 && rnd.nextDouble() < spec.nodeDeathProbability()) {
                    steps.add(new Step(actor, Action.NODE_DEATH, rnd.nextLong()));
                }
            }
        }
        return steps;
    }

    /** A Fisher–Yates shuffle of {@code [0, n)} driven by the shared {@link Random} (so it stays part of the seed). */
    private static int[] shuffledOrder(int n, Random rnd) {
        int[] order = new int[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        for (int i = n - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int tmp = order[i];
            order[i] = order[j];
            order[j] = tmp;
        }
        return order;
    }
}
