package com.humanfactor.emf.repository.it.torture;

import java.util.function.Predicate;

/**
 * Delta-debugging shrinker for a failing {@link ScenarioSpec} (design note §"Recommended shape", item 6 — "replay +
 * shrink on failure"). A torture failure first shows up in a large soak — say 8 clients × 60 rounds × 6 edits — where
 * the actual trigger is a handful of steps. {@link #shrink} greedily reduces each dimension (clients, rounds,
 * edits-per-round) to the smallest value at which a caller-supplied predicate still reproduces the failure, iterating
 * to a fixpoint since shrinking one dimension can unlock another. The seed is held fixed, so every candidate is a
 * fully reproducible run; the result is the minimal spec that still fails, which is what a human then debugs.
 *
 * <p>The predicate is injected rather than hard-wired to "the harness threw", so the shrinker is a general utility
 * (and independently testable against a synthetic failure region). {@link #reproducesFailure} is the usual predicate:
 * run the scenario and treat any throwable — a convergence/oracle assertion or an unexpected error — as a reproduction.
 */
final class TortureShrinker {

    private TortureShrinker() {
    }

    /**
     * Returns the smallest {@code spec} (by clients, then rounds, then edits-per-round) for which {@code stillFails}
     * holds, starting from {@code failing}. Assumes {@code stillFails.test(failing)} is already true; if it is not,
     * {@code failing} is returned unchanged.
     */
    static ScenarioSpec shrink(ScenarioSpec failing, Predicate<ScenarioSpec> stillFails) {
        if (!stillFails.test(failing)) {
            return failing;
        }
        ScenarioSpec best = failing;
        boolean progressed = true;
        while (progressed) {
            progressed = false;
            // Two clients is the floor for a concurrency bug; a single-client failure legitimately shrinks to one.
            ScenarioSpec byClients = reduce(best, best.clients(), 1, stillFails, ScenarioSpec::withClients);
            if (byClients != best) {
                best = byClients;
                progressed = true;
            }
            ScenarioSpec byRounds = reduce(best, best.rounds(), 1, stillFails, ScenarioSpec::withRounds);
            if (byRounds != best) {
                best = byRounds;
                progressed = true;
            }
            ScenarioSpec byEdits = reduce(best, best.editsPerRound(), 1, stillFails, ScenarioSpec::withEditsPerRound);
            if (byEdits != best) {
                best = byEdits;
                progressed = true;
            }
        }
        return best;
    }

    /**
     * Finds the smallest value in {@code [floor, current)} for which the {@code with}-derived spec still fails, and
     * returns that spec — or {@code base} unchanged if no smaller value reproduces. Scanning upward from the floor
     * returns the minimum in a single pass.
     */
    private static ScenarioSpec reduce(ScenarioSpec base, int current, int floor, Predicate<ScenarioSpec> stillFails,
                                       java.util.function.BiFunction<ScenarioSpec, Integer, ScenarioSpec> with) {
        for (int value = floor; value < current; value++) {
            ScenarioSpec candidate = with.apply(base, value);
            if (stillFails.test(candidate)) {
                return candidate;
            }
        }
        return base;
    }

    /** The usual predicate: a spec "fails" when running it throws (an oracle assertion or any other error). */
    static boolean reproducesFailure(ScenarioSpec spec) {
        try {
            TortureHarness.run(spec);
            return false;
        } catch (Throwable reproduced) {
            return true;
        }
    }
}
