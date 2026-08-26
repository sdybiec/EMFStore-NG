package com.humanfactor.emf.repository.sample.extlibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.sample.extlibrary.ReadOnlyFollowerTour.TourResult;
import org.junit.jupiter.api.Test;

/**
 * Keeps the follower sample honest: runs {@link ReadOnlyFollowerTour} end to end over a real loopback server and
 * asserts the properties the design note claims — replicas converge over the push channel, reads are served locally
 * at a rate wholly decoupled from server round-trips, a commit costs a replica a delta rather than a model, reads
 * survive the repository being stopped outright, and the replicas catch back up on their own afterwards.
 *
 * <p>The tour asserts most of this internally (it throws on any violated invariant), so this test is deliberately
 * thin — it exists so the properties are checked by {@code mvn test}, and so a regression surfaces as a named
 * assertion rather than a stack trace out of a demo.
 */
class ReadOnlyFollowerTourTest {

    @Test
    void followersConvergeServeLocallyAndSurviveAnOutage() {
        TourResult result = new ReadOnlyFollowerTour().run();

        assertEquals(3, result.followers(), "the tour attaches three follower replicas");
        assertTrue(result.converged(), "every follower must reach the curator's head over the push channel");
        assertTrue(result.survivedOutage(), "reads must keep answering from the last good version while down");
        assertTrue(result.recovered(), "the replicas must catch back up once the repository returns");

        // The load asymmetry is the whole point: reads are local and plentiful, round-trips are per-commit and few.
        assertTrue(result.readsServed() > 20_000, "the tour should serve a substantial read volume locally");
        assertTrue(result.roundTrips() * 100 < result.readsServed(),
                "server round-trips (" + result.roundTrips() + ") must stay orders of magnitude below reads served ("
                        + result.readsServed() + ")");

        // A commit costs a replica the operations of that commit, not the size of the model it lands on.
        assertTrue(result.spanOperations() > 0, "the curator's edit must produce a non-empty change span");
        assertTrue(result.spanOperations() < result.modelElements(),
                "the change span (" + result.spanOperations() + " ops) must be far smaller than the model ("
                        + result.modelElements() + " elements)");
    }
}
