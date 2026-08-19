package com.humanfactor.emf.repository.sample.extlibrary;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.sample.extlibrary.ExtendedLibraryTour.TourResult;
import org.junit.jupiter.api.Test;

/**
 * Keeps the sample honest: runs the narrated {@link ExtendedLibraryTour} end to end and asserts the working spine
 * actually converges over the Extended Library. Because the tour is deterministic (fixed seed model, hand-supplied
 * commit timestamps, stable element ids), this is a stable regression guard, not a flaky demo.
 */
class ExtendedLibraryTourTest {

    @Test
    void tourConvergesOverTheExtendedLibrary() {
        TourResult result = new ExtendedLibraryTour().run();

        assertTrue(result.converged(),
                "both librarians' EMF replicas must converge to the one server head after the merge");
        assertTrue(result.headElementCount() > 0, "the converged library should hold elements");
    }
}
