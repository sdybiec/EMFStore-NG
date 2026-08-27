package com.humanfactor.emf.repository.sample.extlibrary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.sample.extlibrary.ProjectionTour.TourResult;
import org.junit.jupiter.api.Test;

/**
 * Keeps the projection sample honest: runs {@link ProjectionTour} end to end over a real loopback server and asserts
 * the properties the design note claims for the two shipped caches — a memo evaluates once per version rather than
 * once per read, a live EMF projection applies spans instead of rebuilding, both advance in lockstep with the
 * replica, and {@code verify()} catches a projection that has silently stopped corresponding to it.
 *
 * <p>Every assertion here is a <b>count</b>, never a duration. The tour prints its timings, and the benchmarks
 * behind {@code docs/published/where-the-cache-goes.html} measure them properly with per-mode forks and
 * median-of-windows; a throughput threshold asserted in a unit test would be flaky on a loaded machine and vacuous
 * on an idle one. The counts are the same claims in the form that cannot be flaky — see the tour's class javadoc.
 *
 * <p>The tour asserts most of this internally, so this test is deliberately thin: it exists so the properties are
 * checked by {@code mvn test}, and so a regression surfaces as a named assertion rather than a stack trace out of a
 * demo.
 */
class ProjectionTourTest {

    @Test
    void projectionsStayInLockstepStayIncrementalAndCatchTheirOwnDrift() {
        TourResult result = new ProjectionTour().run();

        assertTrue(result.lockstep(), "both projections must carry the replica's version after a commit");
        assertTrue(result.driftDetected(), "verify() must catch a projection that missed a span");
        assertTrue(result.driftReportedOffLock(),
                "a sampling verifier must report drift while a concurrent reader runs to completion");

        // Option B: the memoized aggregate is evaluated once per version, whatever the read volume. Two versions
        // are read during the tour, so two evaluations — and the read count is four orders of magnitude larger.
        assertEquals(2, result.memoEvaluations(),
                "an O(model) aggregate must be evaluated once per version read, not once per read");
        assertTrue(result.memoReads() > 20_000,
                "the tour should serve a substantial read volume from the memo (" + result.memoReads() + ")");

        // Option D: spans are applied, not rebuilt. Three commits land, each a single-attribute edit, so three
        // operations reach a model of 205 elements.
        assertTrue(result.stayedIncremental(),
                "the live projection must mutate one resource — a new resource object would mean it rebuilt");
        assertTrue(result.spanOperations() > 0, "the curator's edit must produce a non-empty change span");
        assertTrue(result.operationsApplied() < result.modelElements(),
                "operations applied across the whole run (" + result.operationsApplied()
                        + ") must stay far below one rebuild of the model (" + result.modelElements()
                        + " elements)");
    }
}
