package com.humanfactor.emf.repository.it.torture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/**
 * The delta-debugging shrinker (design note §"Recommended shape", item 6). Its logic is tested against a synthetic
 * failure region so the assertions are exact and fast; the real predicate ({@link TortureShrinker#reproducesFailure})
 * is smoke-tested against an actually-passing scenario.
 */
class TortureShrinkerTest {

    @Test
    void shrinksToTheMinimalSpecInaSyntheticFailureRegion() {
        // The "bug" reproduces only with >= 3 concurrent clients and >= 4 rounds; edits-per-round is irrelevant.
        Predicate<ScenarioSpec> fails = s -> s.clients() >= 3 && s.rounds() >= 4;
        ScenarioSpec start = ScenarioSpec.defaults().withClients(8).withRounds(60).withEditsPerRound(6).withSeed(99L);

        ScenarioSpec min = TortureShrinker.shrink(start, fails);

        assertEquals(3, min.clients(), "clients shrink to the 3-client floor of the region");
        assertEquals(4, min.rounds(), "rounds shrink to the 4-round floor of the region");
        assertEquals(1, min.editsPerRound(), "an irrelevant dimension shrinks all the way to 1");
        assertEquals(99L, min.seed(), "the seed is held fixed so every candidate stays reproducible");
        assertTrue(fails.test(min), "the shrunk spec still reproduces");
    }

    @Test
    void aSingleClientFailureShrinksAllTheWayToOneClient() {
        Predicate<ScenarioSpec> fails = s -> s.rounds() >= 2; // independent of client count
        ScenarioSpec min = TortureShrinker.shrink(ScenarioSpec.defaults().withClients(6).withRounds(10), fails);
        assertEquals(1, min.clients());
        assertEquals(2, min.rounds());
    }

    @Test
    void aSpecThatDoesNotReproduceIsReturnedUnchanged() {
        Predicate<ScenarioSpec> neverFails = s -> false;
        ScenarioSpec spec = ScenarioSpec.defaults().withClients(4).withRounds(5);
        assertEquals(spec, TortureShrinker.shrink(spec, neverFails));
    }

    @Test
    void reproducesFailureIsFalseForaPassingScenario() throws Exception {
        // Sanity that the real predicate wiring runs the harness and reports a clean pass as "not reproduced",
        // so shrinking with it leaves an already-green scenario untouched.
        ScenarioSpec passing = ScenarioSpec.defaults().withClients(2).withRounds(2).withSeed(1L);
        TortureHarness.run(passing); // it genuinely converges
        assertFalse(TortureShrinker.reproducesFailure(passing));
        assertEquals(passing, TortureShrinker.shrink(passing, TortureShrinker::reproducesFailure));
    }
}
