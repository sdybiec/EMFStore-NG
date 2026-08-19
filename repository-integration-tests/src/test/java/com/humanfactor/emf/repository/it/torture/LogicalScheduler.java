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

    enum Action { EDIT, SYNC, CRASH }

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
                    steps.add(new Step(actor, Action.CRASH, 0L));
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
