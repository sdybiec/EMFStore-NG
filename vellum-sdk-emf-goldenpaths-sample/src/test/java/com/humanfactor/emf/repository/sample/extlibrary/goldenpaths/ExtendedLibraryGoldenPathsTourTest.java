package com.humanfactor.emf.repository.sample.extlibrary.goldenpaths;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Runs the Golden-Paths tour's asserted core loop headlessly, so CI keeps the type-safe sample honest — every
 * {@code require(...)} in {@link ExtendedLibraryGoldenPathsTour#run()} is an assertion.
 */
class ExtendedLibraryGoldenPathsTourTest {

    @Test void theGoldenPathsTourConverges() {
        assertDoesNotThrow(() -> new ExtendedLibraryGoldenPathsTour().run());
    }
}
